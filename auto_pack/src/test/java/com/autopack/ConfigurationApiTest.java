package com.autopack;

import com.autopack.dto.ConfigurationUploads;
import com.autopack.service.ConfigurationCatalogService;
import com.autopack.service.ConfigurationPackService;
import com.autopack.service.SystemSettings;
import com.autopack.util.ReleaseVersion;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.*;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ConfigurationApiTest {
    @Autowired MockMvc mvc;
    @Autowired ConfigurationCatalogService catalog;
    @Autowired ObjectMapper mapper;

    private MockMultipartHttpServletRequestBuilder request(String code) throws Exception {
        return configurationRequest("/api/release/prepare",code).file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql","SELECT 1;")));
    }
    private MockMultipartHttpServletRequestBuilder configurationRequest(String endpoint,String code) {
        MockMultipartHttpServletRequestBuilder request=multipart(endpoint);
        request.param("version","T-BPS_V"+code+"_B30.1").param("batchNo","26年12月独立").param("environment","T5").param("configurationVersion","v2612.1.0");
        return request;
    }
    private MockMultipartFile upload(String level,JsonNode spec,byte[] bytes) {
        String name=level.equals("file")?spec.get("uploadName").asText():"input.yml";
        return new MockMultipartFile(level+"Config_"+spec.get("componentCode").asText()+"_"+spec.get("node").asText(),name,"application/octet-stream",bytes);
    }
    static byte[] customer() throws Exception {
        String ns=XlsxWorkbook.NS;
        return ExecutionArchiveReaderTest.zip("xl/workbook.xml","<workbook xmlns=\""+ns+"\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"参数客户化信息\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
                "xl/_rels/workbook.xml.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/></Relationships>",
                "xl/worksheets/sheet1.xml","<worksheet xmlns=\""+ns+"\"><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>参数KEY</t></is></c><c r=\"B1\" t=\"inlineStr\"><is><t>g02-fj</t></is></c><c r=\"C1\" t=\"inlineStr\"><is><t>g02-fk</t></is></c></row><row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>${TEST_SECRET}</t></is></c><c r=\"B2\" t=\"inlineStr\"><is><t>fake-private-value</t></is></c></row></sheetData></worksheet>");
    }
    private XlsxWorkbook workbook(byte[] bytes) { return new XlsxWorkbook(bytes); }
    private String text(byte[] bytes) {
        XlsxWorkbook book=workbook(bytes);StringBuilder result=new StringBuilder();
        for(XlsxWorkbook.Row row:book.rows(book.sheetNames().get(0),10)) result.append(row.values);
        return result.toString();
    }

    @Test void allFourModulesDeliverOriginalApplicationFilesAndGenerateProductionMetadata() throws Exception {
        for(String[] module:new String[][]{{"DFILE","02.0D"},{"OFILE","02.0H"},{"FILEGD","02.1D"},{"FILEGO","02.1H"}}) {
            JsonNode definition=catalog.forModule(module[0]);String component=definition.get("applicationFiles").get(0).get("componentCode").asText();
            boolean configurationOnly=module[0].startsWith("FILEG");
            MockMultipartHttpServletRequestBuilder request=configurationOnly?configurationRequest("/api/release/prepare",module[1]):request(module[1]);
            byte[] yml=("# 原样保留 GBK 注释\r\npassword: ${TEST_SECRET}\r\n").getBytes(Charset.forName("GB18030")),customer=customer();
            for(JsonNode spec:definition.get("applicationFiles")) if(spec.get("componentCode").asText().equals(component)) request.file(upload("application",spec,yml));
            request.file(new MockMultipartFile("parameterCustomization","参数客户化信息.xlsx","application/octet-stream",customer));
            Map<String,byte[]> release=ZipTestUtils.prepare(mvc,mapper,request);
            String prefix="exe/param/参数配置/应用级配置/";
            Map<String,byte[]> application=ZipTestUtils.entries(release.get(prefix+"参数客户化模板-应用级.zip"));
            assertFalse(application.keySet().stream().anyMatch(name->name.startsWith("参数客户化模板-应用级/")));
            assertArrayEquals(customer,application.get("参数客户化信息.xlsx"));
            for(JsonNode spec:definition.get("applicationFiles")) if(spec.get("componentCode").asText().equals(component)) assertArrayEquals(yml,application.get(spec.get("archivePath").asText()));
            XlsxWorkbook info=workbook(application.get("应用级配置参数信息.xlsx"));
            List<XlsxWorkbook.Row> rows=info.rows(info.sheetNames().get(0),9);assertEquals(3,rows.size());
            for(XlsxWorkbook.Row row:rows.subList(1,rows.size())) {
                assertEquals("v2612.1.0",row.get(1));assertEquals("26年12月独立",row.get(5));
                assertEquals("T-BPS_V"+module[1]+"_B30.1",row.get(6));assertEquals("生产环境",row.get(8));
            }
            assertEquals(2,release.keySet().stream().filter(name->name.startsWith(prefix+"T-BPS+")&&name.endsWith(".xlsx")).count());
            for(Map.Entry<String,byte[]> entry:release.entrySet()) if(entry.getKey().startsWith(prefix+"T-BPS+")&&entry.getKey().endsWith(".xlsx")) {
                assertTrue(text(entry.getValue()).contains("生产环境"));assertTrue(text(entry.getValue()).contains("v2612.1.0"));assertFalse(text(entry.getValue()).contains("T5"));
            }
            String manifest=ZipTestUtils.metadata(release).toPrettyString();
            assertFalse(manifest.contains("fake-private-value"));assertTrue(manifest.contains("\"environment\" : \"T5\""));
            byte[] flow=release.entrySet().stream().filter(entry->entry.getKey().contains("/deployflow/")&&entry.getKey().endsWith(".xlsx")).findFirst().get().getValue();
            assertTrue(workbook(flow).rows("作业列表",3).stream().anyMatch(row->row.get(1).equals("TSF部署组")&&row.get(2).contains(component.startsWith("filegw")?"service-filegw":"application-"+component.substring(component.lastIndexOf('_')+1))));
            if(configurationOnly) {
                assertFalse(release.keySet().stream().anyMatch(name->name.startsWith("exe/script/")||name.startsWith("reldoc/")&&!name.equals("reldoc/")));
                assertFalse(workbook(flow).rows("作业列表",3).stream().anyMatch(row->row.get(1).equals("脚本")));
                assertEquals(0,ZipTestUtils.metadata(release).get("sourceFiles").size());
            }
            assertFalse(release.keySet().stream().anyMatch(name->name.startsWith("exe/tsf/")||name.endsWith("_tsf.zip")),"Config publication does not fabricate a binary TSF package");
        }
    }

    @Test void fileLevelConfigurationCanBePackedAndValidatedWithoutExecutionCode() throws Exception {
        JsonNode specs=catalog.forModule("DFILE").get("fileFiles");
        String component=specs.get(0).get("componentCode").asText();
        for(String endpoint:Arrays.asList("/api/release/pack","/api/release/deployflow/validate")) {
            MockMultipartHttpServletRequestBuilder request=configurationRequest(endpoint,"02.0D");
            for(JsonNode spec:specs)if(spec.get("componentCode").asText().equals(component)) {
                request.file(upload("file",spec,"<Configuration/>".getBytes(StandardCharsets.UTF_8)));
            }
            mvc.perform(request).andExpect(status().isOk());
        }
    }

    @Test void textModulesGenerateTwoXmlArchivesAndTwoReleaseListsWithOnlySelectedComponent() throws Exception {
        for(String[] module:new String[][]{{"DFILE","02.0D"},{"OFILE","02.0H"}}) {
            JsonNode definition=catalog.forModule(module[0]);String component=definition.get("fileFiles").get(0).get("componentCode").asText();
            MockMultipartHttpServletRequestBuilder request=request(module[1]);byte[] xml="<?xml version=\"1.0\"?><Configuration><Property value=\"${KEEP_ME}\"/></Configuration>\r\n".getBytes(StandardCharsets.UTF_8);
            for(JsonNode spec:definition.get("fileFiles")) if(spec.get("componentCode").asText().equals(component)) request.file(upload("file",spec,xml));
            Map<String,byte[]> release=ZipTestUtils.prepare(mvc,mapper,request);
            assertEquals(2,release.keySet().stream().filter(name->name.contains("/文件级配置/")&&name.endsWith(".zip")).count());
            assertEquals(2,release.keySet().stream().filter(name->name.contains("/文件级配置/")&&name.endsWith(".xlsx")).count());
            assertFalse(release.keySet().stream().anyMatch(name->name.contains("/应用级配置/")));
            for(JsonNode spec:definition.get("fileFiles")) {
                if(!spec.get("componentCode").asText().equals(component)) continue;
                String node=spec.get("node").asText();
                String prefix="exe/param/参数配置/文件级配置/T-BPS+"+node+"+文件级配置参数批量发布信息_";
                byte[] data=release.entrySet().stream().filter(e->e.getKey().startsWith(prefix) && e.getKey().endsWith(".xlsx")).findFirst().get().getValue();
                XlsxWorkbook book=workbook(data);
                List<XlsxWorkbook.Row> releaseRows=book.rows(book.sheetNames().get(0),7);
                assertEquals(2,releaseRows.size());
                int nameColumn=releaseRows.get(0).values.indexOf("配置名称");
                assertTrue(nameColumn>=0);
                assertEquals(spec.get("configName").asText(),releaseRows.get(1).get(nameColumn));
                assertEquals(spec.get("deployGroup").asText(),releaseRows.get(1).get(6));
            }
            for(Map.Entry<String,byte[]> entry:release.entrySet()) if(entry.getKey().contains("/文件级配置/")&&entry.getKey().endsWith(".zip")) {
                Map<String,byte[]> inner=ZipTestUtils.entries(entry.getValue());assertEquals(2,inner.size());
                assertTrue(inner.keySet().stream().noneMatch(name->name.contains("/")),"File-level ZIP directly contains XML and its information workbook");
                assertArrayEquals(xml,inner.entrySet().stream().filter(item->item.getKey().endsWith("+log4j2.xml")).findFirst().get().getValue());
                byte[] info=inner.entrySet().stream().filter(item->item.getKey().endsWith(".xlsx")).findFirst().get().getValue();
                String text=text(info);assertTrue(text.contains("/appuser/logconfig/"));assertTrue(text.contains("log4j2.xml"));assertTrue(text.contains("生产环境"));
                XlsxWorkbook book=workbook(info);
                List<XlsxWorkbook.Row> infoRows=book.rows(book.sheetNames().get(0),10);
                for(XlsxWorkbook.Row row:infoRows.subList(1,infoRows.size())) {
                    assertArrayEquals(xml,inner.get(row.get(0)+"+"+row.get(2)));
                    assertEquals("/appuser/logconfig/",row.get(3));
                    assertEquals("26年12月独立",row.get(6));
                    assertEquals("T-BPS_V"+module[1]+"_B30.1",row.get(7));
                }
            }
        }
    }

    @Test void configuredPublicationNameAppearsInBothFileLevelWorkbooksForEachNode(@TempDir Path workspace) throws Exception {
        SystemSettings settings=new SystemSettings(workspace.toString(),mapper);
        SystemSettings.Values update=new SystemSettings.Values();
        for(String node:Arrays.asList("fj","fk"))
            update.getPublicationConfigNames().put("DFILE|fileConfig_tbpsd_ol_"+node,"本次日志配置_"+node);
        settings.save(update);
        ConfigurationCatalogService configuredCatalog=new ConfigurationCatalogService(settings);
        ConfigurationPackService service=new ConfigurationPackService(configuredCatalog);
        Map<String,MultipartFile> inputs=new LinkedHashMap<>();
        byte[] xml="<Configuration/>".getBytes(StandardCharsets.UTF_8);
        for(JsonNode spec:configuredCatalog.forModule("DFILE").get("fileFiles")) {
            if(!"tbpsd_ol".equals(spec.get("componentCode").asText())) continue;
            MultipartFile file=upload("file",spec,xml);
            inputs.put(file.getName(),file);
        }
        Map<String,byte[]> packed=service.generate(ReleaseVersion.parse("T-BPS_V02.0D_B30"),"2612",
                new ConfigurationUploads("v1",inputs,null,true)).getFiles();
        for(String node:Arrays.asList("fj","fk")) {
            String folder="文件级配置/T-BPS+";
            byte[] archive=packed.entrySet().stream().filter(e->e.getKey().startsWith(folder+"nm+"+node+"_")).findFirst().get().getValue();
            Map<String,byte[]> inner=ZipTestUtils.entries(archive);
            assertArrayEquals(xml,inner.get("tbpsd_log4j2_ol_"+node+"+log4j2.xml"));
            byte[] info=inner.entrySet().stream().filter(e->e.getKey().endsWith(".xlsx")).findFirst().get().getValue();
            byte[] release=packed.entrySet().stream().filter(e->e.getKey().startsWith(folder+node+"+文件级配置参数批量发布信息_")).findFirst().get().getValue();
            for(byte[] xlsx:Arrays.asList(info,release)) {
                XlsxWorkbook book=workbook(xlsx);
                List<XlsxWorkbook.Row> rows=book.rows(book.sheetNames().get(0),10);
                assertEquals(2,rows.size());
                int configColumn=rows.get(0).values.indexOf("配置名称");
                assertTrue(configColumn>=0);
                assertEquals("本次日志配置_"+node,rows.get(1).get(configColumn));
            }
        }
    }

    @Test void fileUploadRejectsPublicationNameWrongNodeAndUnknownXmlEvenForExplicitMultipartSlots() throws Exception {
        for(String validate:Arrays.asList("true","false")) {
            for(String invalid:Arrays.asList("tbpsd_log4j2_ol_fj.xml","tbpsd_log4j2_ol_fk+log4j2.xml","other+log4j2.xml")) {
                byte[] xml="<Configuration/>".getBytes(StandardCharsets.UTF_8);
                MockMultipartHttpServletRequestBuilder req=configurationRequest("/api/release/prepare","02.0D");
                req.param("validateConfigurationNames",validate);
                req.file(new MockMultipartFile("fileConfig_tbpsd_ol_fj",invalid,"application/xml",xml))
                        .file(new MockMultipartFile("fileConfig_tbpsd_ol_fk","tbpsd_log4j2_ol_fk+log4j2.xml","application/xml",xml));
                mvc.perform(req).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("tbpsd_log4j2_ol_fj+log4j2.xml")));
            }
        }
    }

    @Test void configurationAndSqlPackageKeepFrontendBatchAndFullVersionForEveryVersionType() throws Exception {
        String[][] inputs={{"B30.1","2611","2611"},{"SP003.2","26年12月独立","26_12"},{"PTF008","2612全量","2612全量"},{"PTF009","26年12月独立批次","26_12"},{"SP010","27年1月独立批次","27_1"}};
        JsonNode definition=catalog.forModule("DFILE");
        for(String[] input:inputs) {
            String version="T-BPS_V02.0D_"+input[0],batch=input[1];
            MockMultipartHttpServletRequestBuilder request=request("02.0D");
            request.with(req->{req.setParameter("version",version);req.setParameter("batchNo",batch);return req;});
            for(String level:Arrays.asList("file","application")) {
                JsonNode specs=definition.get(level.equals("file")?"fileFiles":"applicationFiles");
                String component=specs.get(0).get("componentCode").asText();
                for(JsonNode spec:specs) if(spec.get("componentCode").asText().equals(component))
                    request.file(upload(level,spec,(level.equals("file")?"<Configuration/>":"key: ${KEEP_ME}").getBytes(StandardCharsets.UTF_8)));
            }
            request.file(new MockMultipartFile("parameterCustomization","参数客户化信息.xlsx","application/octet-stream",customer()));
            Map<String,byte[]> release=ZipTestUtils.prepare(mvc,mapper,request);
            assertTrue(release.containsKey("exe/script/version_sql_"+input[2]+".zip"));
            JsonNode manifest=ZipTestUtils.metadata(release);
            assertEquals(batch,manifest.get("batchNo").asText());
            assertEquals(batch,manifest.get("batchFileName").asText());
            assertEquals(input[2],manifest.get("sqlBatchFileName").asText());
            assertEquals(version,manifest.get("configuration").get("softwareVersion").asText());
            int informationTables=0;
            for(Map.Entry<String,byte[]> entry:release.entrySet()) {
                if(!entry.getKey().contains("exe/param/")||!entry.getKey().endsWith(".zip")) continue;
                for(Map.Entry<String,byte[]> nested:ZipTestUtils.entries(entry.getValue()).entrySet()) {
                    if(!nested.getKey().contains("配置参数信息")||!nested.getKey().endsWith(".xlsx")) continue;
                    XlsxWorkbook book=workbook(nested.getValue());
                    List<XlsxWorkbook.Row> rows=book.rows(book.sheetNames().get(0),10);
                    int batchColumn=rows.get(0).values.indexOf("批次号"),versionColumn=rows.get(0).values.indexOf("应用软件版本号");
                    assertTrue(batchColumn>=0);assertTrue(versionColumn>=0);
                    for(XlsxWorkbook.Row row:rows.subList(1,rows.size())) {
                        assertEquals(batch,row.get(batchColumn));assertEquals(version,row.get(versionColumn));
                    }
                    informationTables++;
                }
            }
            assertEquals(3,informationTables,"Two file-level node lists and one application-level list");
        }
    }

    @Test void rejectsMissingNodeCustomerWrongModuleAndUnsafeXml() throws Exception {
        JsonNode specs=catalog.forModule("DFILE").get("applicationFiles");JsonNode first=specs.get(0);
        mvc.perform(request("02.0D").file(upload("application",first,"a: b".getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("两节点")));
        MockMultipartHttpServletRequestBuilder noCustomer=request("02.0D");
        for(JsonNode spec:specs) if(spec.get("componentCode").equals(first.get("componentCode"))) noCustomer.file(upload("application",spec,"a: b".getBytes(StandardCharsets.UTF_8)));
        mvc.perform(noCustomer).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("客户化信息")));
        JsonNode xmlSpec=catalog.forModule("DFILE").get("fileFiles").get(0);
        mvc.perform(request("02.1D").file(upload("file",xmlSpec,"<Configuration/>".getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isBadRequest());
        MockMultipartHttpServletRequestBuilder unsafe=request("02.0D");
        for(JsonNode spec:catalog.forModule("DFILE").get("fileFiles")) if(spec.get("componentCode").equals(xmlSpec.get("componentCode"))) unsafe.file(upload("file",spec,"<!DOCTYPE a SYSTEM 'file:///never-read'><a/>".getBytes(StandardCharsets.UTF_8)));
        mvc.perform(unsafe).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("DOCTYPE")));
    }

    @Test void duplicateSlotsAndEmptyConfigurationVersionAreRejectedAndCatalogIsAvailable() throws Exception {
        mvc.perform(get("/api/configuration/catalog").param("version","T-BPS_V02.1H_B30"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fileLevelEnabled").value(false)).andExpect(jsonPath("$.applicationFiles.length()").value(2));
        JsonNode spec=catalog.forModule("DFILE").get("fileFiles").get(0);
        MockMultipartFile file=upload("file",spec,"<a/>".getBytes(StandardCharsets.UTF_8));
        mvc.perform(request("02.0D").file(file).file(file)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("重复")));
        MockMultipartHttpServletRequestBuilder blank=request("02.0D");blank.with(req->{req.setParameter("configurationVersion","");return req;});blank.file(file);
        mvc.perform(blank).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("配置版本号")));
    }
}
