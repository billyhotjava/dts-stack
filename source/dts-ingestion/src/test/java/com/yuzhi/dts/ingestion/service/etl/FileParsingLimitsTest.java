package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;

class FileParsingLimitsTest {
    private byte[] zip(String xml) throws Exception {
        var bytes=new ByteArrayOutputStream();try(var out=new ZipOutputStream(bytes)){
            out.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));out.write(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8));out.closeEntry();
        } return bytes.toByteArray();
    }
    @Test void rejectsDtdBeforeCreatingTheWorkbook() throws Exception {
        byte[] file=zip("<!DOCTYPE worksheet [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><worksheet>&x;</worksheet>");
        assertThatThrownBy(()->FileParsingLimits.workbook(file)).isInstanceOf(IOException.class)
            .hasMessageContaining("XML");
    }
    @Test void rejectsTooManyRowsBeforePoiDomAllocation() throws Exception {
        StringBuilder xml=new StringBuilder("<worksheet xmlns='http://schemas.openxmlformats.org/spreadsheetml/2006/main'><sheetData>");
        for(int i=0;i<100002;i++)xml.append("<row/>");xml.append("</sheetData></worksheet>");
        byte[] file=zip(xml.toString());
        assertThatThrownBy(()->FileParsingLimits.workbook(file)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void nestedOperationsShareOneSlotAndAlwaysReleaseIt() throws Exception {
        try(var outer=FileParsingLimits.operation();var inner=FileParsingLimits.operation()) {
            var worker=Executors.newSingleThreadExecutor();
            try {
                var denied=worker.submit(()->{try(var ignored=FileParsingLimits.operation()){return false;}
                    catch(IllegalStateException busy){return busy.getMessage().startsWith("FILE_PROCESSING_BUSY");}});
                assertThat(denied.get(2,TimeUnit.SECONDS)).isTrue();
            }finally{worker.shutdownNow();}
        }
        try(var released=FileParsingLimits.operation()){assertThat(released).isNotNull();}
    }
    @Test void ordinaryWorkbookPassesSecurePreflight() throws Exception {
        byte[] file;try(var workbook=new org.apache.poi.xssf.usermodel.XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            workbook.createSheet("data").createRow(0).createCell(0).setCellValue("原值");workbook.write(bytes);file=bytes.toByteArray();
        }
        try(var workbook=FileParsingLimits.workbook(file)){assertThat(workbook.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("原值");}
    }
}
