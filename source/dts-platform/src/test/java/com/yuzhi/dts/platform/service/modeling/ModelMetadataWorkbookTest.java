package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class ModelMetadataWorkbookTest {
    @Test void currentTemplateIsReadableAndDoesNotInventPhysicalOrSourceState() {
        var result=ModelMetadataWorkbook.preview(ModelMetadataWorkbook.template(),"MODELS",0,1,"INTERNAL");
        assertThat(result.models()).hasSize(1);
        var source=result.models().getFirst();
        assertThat(source.modelType()).isEqualTo(ModelType.SOURCE);
        assertThat(source.fields()).extracting(ModelField::name).containsExactly("id","name");
        assertThat(source.dependsOn()).isEmpty();
    }
    @Test void recognizesChineseHeadersMixedTypesAndLeadingZeroStringsWithoutReturningBusinessRows()throws Exception{
        byte[] bytes;
        try(var w=new XSSFWorkbook()){
            var s=w.createSheet("台账");var h=s.createRow(0);h.createCell(0).setCellValue("设备编号");h.createCell(1).setCellValue("amount");
            var a=s.createRow(1);a.createCell(0).setCellValue("0012");a.createCell(1).setCellValue(2.5);
            var b=s.createRow(2);b.createCell(0).setCellValue("0013");b.createCell(1).setCellValue("待确认");
            bytes=ModelWorkbookIO.write(w);
        }
        var result=ModelMetadataWorkbook.preview(bytes,"FIELDS",0,1,"INTERNAL");
        assertThat(result.models()).isEmpty();
        assertThat(result.recognizedFields()).extracting(ModelField::name).containsExactly("field_1","amount");
        assertThat(result.recognizedFields()).extracting(ModelField::dataType).containsExactly("text","text");
        assertThat(result.recognizedFields()).allMatch(ModelField::nullable);
        assertThat(new ObjectMapper().writeValueAsString(result)).doesNotContain("0012","0013","待确认");
    }
    @Test void formulasAreRejectedEvenOnUnselectedSheets()throws Exception{
        byte[] bytes;
        try(var w=new XSSFWorkbook()){
            w.createSheet("a").createRow(0).createCell(0).setCellValue("name");
            w.createSheet("b").createRow(0).createCell(0).setCellFormula("1+1");bytes=ModelWorkbookIO.write(w);
        }
        assertThatThrownBy(()->ModelMetadataWorkbook.preview(bytes,"FIELDS",0,1,"INTERNAL")).isInstanceOf(ModelSpecException.class).hasMessageContaining("公式");
    }
    @Test void unsafeNamesAndMissingReferencePinsAreRejectedBeforeAnyDraftWrite()throws Exception{
        byte[] bad;
        try(var w=ModelWorkbookIO.read(ModelMetadataWorkbook.template())){
            w.getSheet("fields").getRow(1).getCell(1).setCellValue("name;drop");
            bad=ModelWorkbookIO.write(w);
        }
        assertThatThrownBy(()->ModelMetadataWorkbook.preview(bad,"MODELS",0,1,"INTERNAL")).hasMessageContaining("字段英文名称");
        byte[] unpinned;
        try(var w=ModelWorkbookIO.read(ModelMetadataWorkbook.template())){
            w.getSheet("fields").getRow(1).getCell(7).setCellValue(UUID.randomUUID().toString());unpinned=ModelWorkbookIO.write(w);
        }
        assertThatThrownBy(()->ModelMetadataWorkbook.preview(unpinned,"MODELS",0,1,"INTERNAL")).hasMessageContaining("同时填写");
    }
    @Test void archiveTraversalExternalRelationshipsAndExpansionBombAreRejected()throws Exception{
        assertThatThrownBy(()->ModelWorkbookIO.read(zip(Map.of("../outside",new byte[1])))).hasMessageContaining("路径");
        var external=zip(Map.of("_rels/.rels",("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"x\" Type=\"x\" TargetMode=\"External\" Target=\"https://example.invalid/private\"/></Relationships>").getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(()->ModelWorkbookIO.read(external)).hasMessageContaining("外部链接");
        assertThatThrownBy(()->ModelWorkbookIO.read(zip(Map.of("large.xml",new byte[8*1024*1024+1])))).hasMessageContaining("解压");
    }
    @Test void exportRetainsRevisionPinsEscapesDictionaryAndEmitsTextCellsRatherThanFormulas()throws Exception{
        var model=mock(ModelSpecView.class);
        when(model.id()).thenReturn(UUID.randomUUID());when(model.revision()).thenReturn(7);when(model.checksum()).thenReturn("a".repeat(64));
        when(model.modelType()).thenReturn(ModelType.SOURCE);when(model.warehouseLayerCode()).thenReturn("ODS_RAW");
        when(model.name()).thenReturn("<script>alert(1)</script>");
        when(model.fields()).thenReturn(List.of(new ModelField("name","=HYPERLINK(\"evil\")","text",true,null,FieldRole.ATTRIBUTE,"INTERNAL",null,false,null)));
        when(model.standardBindings()).thenReturn(List.of());when(model.dependsOn()).thenReturn(List.of());when(model.dimensionRefs()).thenReturn(List.of());when(model.metricRefs()).thenReturn(List.of());
        Map<String,byte[]> entries=new LinkedHashMap<>();
        try(var input=new ZipInputStream(new ByteArrayInputStream(ModelMetadataExportEncoder.encode(List.of(model),new ObjectMapper())))){
            ZipEntry e;while((e=input.getNextEntry())!=null)entries.put(e.getName(),input.readAllBytes());
        }
        assertThat(entries.keySet()).containsExactly("model-metadata-v1.xlsx","model-definitions.json","dictionary.html","manifest.json");
        assertThat(new String(entries.get("dictionary.html"),StandardCharsets.UTF_8)).doesNotContain("<script>").contains("&lt;script&gt;");
        try(var w=ModelWorkbookIO.read(entries.get("model-metadata-v1.xlsx"))){
            assertThat(w.getSheet("fields").getRow(1).getCell(2).getCellType()).isEqualTo(CellType.STRING);
            assertThat(w.getSheet("models").getRow(1).getCell(ModelMetadataWorkbook.MODEL_HEADERS.indexOf("model_revision")).getStringCellValue()).isEqualTo("7");
        }
        var exported=ModelMetadataWorkbook.preview(entries.get("model-metadata-v1.xlsx"),"MODELS",0,1,"INTERNAL");
        assertThat(exported.models().getFirst().fields().getFirst().displayName()).startsWith("=HYPERLINK");
        var manifest=new ObjectMapper().readTree(entries.get("manifest.json"));
        for(var file:manifest.get("files")) assertThat(ModelWorkbookIO.sha256(entries.get(file.get("path").asText()))).isEqualTo(file.get("sha256").asText());
    }
    @Test void metadataTemplateDoesNotRequireSharedDefinitionsAndIgnoresOldDefinitionColumns()throws Exception {
        assertThat(ModelMetadataWorkbook.MODEL_HEADERS).doesNotContain("dimension_definition_id","dimension_revision");
        assertThat(ModelMetadataWorkbook.FIELD_HEADERS).doesNotContain("dimension_attribute_code");
        byte[] legacy;
        try(var w=ModelWorkbookIO.read(ModelMetadataWorkbook.template())) {
            var sheet=w.getSheet("models");int index=sheet.getRow(0).getLastCellNum();
            sheet.getRow(0).createCell(index).setCellValue("dimension_definition_id");
            sheet.getRow(0).createCell(index+1).setCellValue("dimension_revision");
            sheet.getRow(1).createCell(index).setCellValue(UUID.randomUUID().toString());
            sheet.getRow(1).createCell(index+1).setCellValue("2");
            var fields=w.getSheet("fields");int attribute=fields.getRow(0).getLastCellNum();
            fields.getRow(0).createCell(attribute).setCellValue("dimension_attribute_code");
            fields.getRow(1).createCell(attribute).setCellValue("OLD_SHARED_KEY");legacy=ModelWorkbookIO.write(w);
        }
        var row=ModelMetadataWorkbook.preview(legacy,"MODELS",0,1,"INTERNAL").models().getFirst();
        assertThat(row.dimensionDefinitionId()).isNullOrEmpty();assertThat(row.dimensionRevision()).isNull();
        assertThat(row.fields()).hasSize(2).allMatch(field->field.dimensionAttributeCode()==null);
    }
    private static byte[] zip(Map<String,byte[]> files)throws IOException{
        try(var out=new ByteArrayOutputStream();var zip=new ZipOutputStream(out)){
            for(var e:files.entrySet()){zip.putNextEntry(new ZipEntry(e.getKey()));zip.write(e.getValue());zip.closeEntry();}
            zip.finish();return out.toByteArray();
        }
    }
}
