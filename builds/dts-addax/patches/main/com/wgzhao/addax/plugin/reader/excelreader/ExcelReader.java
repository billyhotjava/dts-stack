/*
 *
 *  * Licensed to the Apache Software Foundation (ASF) under one
 *  * or more contributor license agreements.  See the NOTICE file
 *  * distributed with this work for additional information
 *  * regarding copyright ownership.  The ASF licenses this file
 *  * to you under the Apache License, Version 2.0 (the
 *  * "License"); you may not use this file except in compliance
 *  * with the License.  You may obtain a copy of the License at
 *  *
 *  *   http://www.apache.org/licenses/LICENSE-2.0
 *  *
 *  * Unless required by applicable law or agreed to in writing,
 *  * software distributed under the License is distributed on an
 *  * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  * KIND, either express or implied.  See the License for the
 *  * specific language governing permissions and limitations
 *  * under the License.
 *
 */

package com.wgzhao.addax.plugin.reader.excelreader;

import com.wgzhao.addax.core.base.Key;
import com.wgzhao.addax.core.element.Record;
import com.wgzhao.addax.core.exception.AddaxException;
import com.wgzhao.addax.core.plugin.RecordSender;
import com.wgzhao.addax.core.spi.Reader;
import com.wgzhao.addax.core.util.Configuration;
import com.wgzhao.addax.storage.util.FileHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static com.wgzhao.addax.core.spi.ErrorCode.CONFIG_ERROR;
import static com.wgzhao.addax.core.spi.ErrorCode.REQUIRED_VALUE;

/**
 * DTS-maintained overlay for Addax 6.0.8 ExcelReader.
 *
 * <p>Identical to upstream except that the task passes the optional {@code sheetName} and
 * {@code sheetIndex} reader parameters to {@link ExcelHelper} (S10DC-167), so offline file access
 * reads the worksheet chosen in the DTS access wizard instead of always the first one.
 */
public class ExcelReader
        extends Reader
{
    public static class Job
            extends Reader.Job
    {

        private static final Logger LOG = LoggerFactory.getLogger(Job.class);

        private Configuration originConfig = null;
        private List<String> sourceFiles;

        @Override
        public void init()
        {
            this.originConfig = this.getPluginJobConf();
            // Compatible with the old version, path is a string before
            String pathInString = this.originConfig.getNecessaryValue(Key.PATH, REQUIRED_VALUE);
            List<String> path;
            if (!pathInString.startsWith("[") && !pathInString.endsWith("]")) {
                path = new ArrayList<>();
                path.add(pathInString);
            }
            else {
                path = this.originConfig.getList(Key.PATH, String.class);
                if (null == path || path.isEmpty()) {
                    throw AddaxException.asAddaxException(REQUIRED_VALUE, "the path is required");
                }
            }

            this.sourceFiles = FileHelper.buildSourceTargets(path);
            if (sourceFiles.isEmpty()) {
                throw AddaxException.asAddaxException(CONFIG_ERROR,
                        "Cannot find any file in path: " + path + ", assuring the path(s) exists and has right permission");
            }
            LOG.info("The number of files to read is: [{}]", this.sourceFiles.size());
        }

        @Override
        public void destroy()
        {
            //
        }

        @Override
        public List<Configuration> split(int adviceNumber)
        {
            LOG.debug("Begin to split...");
            List<Configuration> readerSplitConfigs = new ArrayList<>();

            int splitNumber = Math.min(this.sourceFiles.size(), adviceNumber);

            List<List<String>> splitSourceFiles = FileHelper.splitSourceFiles(this.sourceFiles, splitNumber);
            for (List<String> files : splitSourceFiles) {
                Configuration splitConfig = this.originConfig.clone();
                splitConfig.set(Key.SOURCE_FILES, files);
                readerSplitConfigs.add(splitConfig);
            }
            LOG.debug("Split finished...");
            return readerSplitConfigs;
        }
    }

    public static class Task
            extends Reader.Task
    {
        private static final Logger LOG = LoggerFactory.getLogger(Task.class);

        private List<String> sourceFiles;
        private boolean header = false;
        private int skipRows = 0;
        private String sheetName;
        private Integer sheetIndex;
        private boolean includeSourceRowNumber;
        private Configuration readerSliceConfig;

        @Override
        public void init()
        {
            readerSliceConfig = this.getPluginJobConf();
            this.sourceFiles = readerSliceConfig.getList(Key.SOURCE_FILES, String.class);
            this.header = readerSliceConfig.getBool("header", false);
            if (this.header) {
                LOG.info("The first row is skipped as a table header");
            }
            this.skipRows = readerSliceConfig.getInt("skipRows", 0);
            if (this.skipRows > 0) {
                LOG.info("The first {} rows is skipped", this.skipRows);
            }
            this.sheetName = readerSliceConfig.getString("sheetName", null);
            this.sheetIndex = readerSliceConfig.getInt("sheetIndex");
            this.includeSourceRowNumber = readerSliceConfig.getBool("includeSourceRowNumber", false);
            if (this.sheetName != null || this.sheetIndex != null) {
                LOG.info("Reading worksheet name=[{}] index=[{}]", this.sheetName, this.sheetIndex);
            }
        }

        @Override
        public void destroy()
        {
            //
        }

        @Override
        public void startRead(RecordSender recordSender)
        {
            for (String file : sourceFiles) {
                LOG.info("begin read file {}", file);
                if (includeSourceRowNumber) validateManagedFile(file);
                try (ExcelHelper excelHelper = new ExcelHelper(header, skipRows, sheetName, sheetIndex, includeSourceRowNumber)) {
                    excelHelper.open(file);
                    Record record = excelHelper.readLine(recordSender.createRecord());
                    while (record != null) {
                        recordSender.sendToWriter(record);
                        record = excelHelper.readLine(recordSender.createRecord());
                    }
                }
            }
        }

        private void validateManagedFile(String file) {
            long maxBytes = readerSliceConfig.getLong("sourceLimits.maxBytes", 20L * 1024 * 1024);
            long maxExpanded = readerSliceConfig.getLong("sourceLimits.maxExpandedBytes", 128L * 1024 * 1024);
            int maxEntries = readerSliceConfig.getInt("sourceLimits.maxZipEntries", 4096);
            if (maxBytes <= 0 || maxExpanded <= 0 || maxEntries <= 0)
                throw AddaxException.asAddaxException(CONFIG_ERROR, "Managed Excel source limits must be positive");
            try {
                java.nio.file.Path path = java.nio.file.Path.of(file);
                long bytes = java.nio.file.Files.size(path);
                if (bytes <= 0 || bytes > maxBytes)
                    throw AddaxException.asAddaxException(com.wgzhao.addax.core.spi.ErrorCode.ILLEGAL_VALUE,
                        "Managed Excel input exceeds the configured file budget");
                long expanded = 0;
                int entries = 0;
                try (var zip = new java.util.zip.ZipInputStream(java.nio.file.Files.newInputStream(path))) {
                    byte[] buffer = new byte[8192];
                    while (zip.getNextEntry() != null) {
                        if (++entries > maxEntries) throw AddaxException.asAddaxException(CONFIG_ERROR,
                            "Managed Excel archive exceeds the entry budget");
                        int read;
                        while ((read = zip.read(buffer)) != -1) {
                            if ((expanded += read) > maxExpanded) throw AddaxException.asAddaxException(
                                com.wgzhao.addax.core.spi.ErrorCode.ILLEGAL_VALUE,
                                "Managed Excel archive exceeds the expanded input budget");
                        }
                    }
                }
            } catch (java.io.IOException failure) {
                throw AddaxException.asAddaxException(com.wgzhao.addax.core.spi.ErrorCode.IO_ERROR,
                    "Managed Excel input could not be checked", failure);
            }
        }
    }
}
