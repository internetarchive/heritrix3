package org.archive.modules.writer;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.archive.io.ArchiveRecord;
import org.archive.io.warc.WARCReader;
import org.archive.io.warc.WARCReaderFactory;
import org.archive.modules.AttachedResource;
import org.archive.modules.CrawlMetadata;
import org.archive.modules.CrawlURI;
import org.archive.modules.fetcher.DefaultServerCache;
import org.archive.modules.warc.AttachedResourceRecordBuilder;
import org.archive.modules.warc.MetadataRecordBuilder;
import org.archive.net.UURIFactory;
import org.archive.spring.ConfigPath;
import org.archive.util.FileUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.archive.format.warc.WARCConstants.HEADER_KEY_CONCURRENT_TO;
import static org.archive.format.warc.WARCConstants.HEADER_KEY_ID;
import static org.archive.format.warc.WARCConstants.HEADER_KEY_PAYLOAD_DIGEST;
import static org.archive.format.warc.WARCConstants.HEADER_KEY_TYPE;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class WARCWriterChainProcessorTest extends WARCWriterProcessorTest {
    @TempDir
    Path tempDir;

    @Override
    protected Object makeModule() throws Exception {
        WARCWriterChainProcessor result = makeTestWARCWriterChainProcessor(tempDir);
        result.start();
        return result;
    }

    @Test
    public void testAttachedResources() throws Exception {
        WARCWriterChainProcessor writer = makeTestWARCWriterChainProcessor(tempDir);
        writer.setChain(List.of(new MetadataRecordBuilder(), new AttachedResourceRecordBuilder()));
        writer.start();
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance("https://example.org/"));
        curi.setFetchStatus(200);
        curi.setContentSize(1);
        byte[] text = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] image = {1, 2, 3};
        curi.getAttachedResources().add(
                new AttachedResource("urn:text:", "text/plain; charset=utf-8", text));
        curi.getAttachedResources().add(new AttachedResource("urn:view:", "image/png", image));
        try {
            writer.process(curi);
        } finally {
            writer.stop();
        }

        File warcDir = new File(new File(tempDir.toFile(),
                WARCWriterChainProcessorTest.class.getSimpleName()), "warcs");
        var records = new ArrayList<ArchiveRecord>();
        var bodies = new ArrayList<byte[]>();
        String metadataId = null;
        try (WARCReader reader = WARCReaderFactory.get(warcDir.listFiles()[0])) {
            for (ArchiveRecord record : reader) {
                Object type = record.getHeader().getHeaderValue(HEADER_KEY_TYPE);
                if ("metadata".equals(type)) {
                    metadataId = (String) record.getHeader().getHeaderValue(HEADER_KEY_ID);
                } else if ("resource".equals(type)) {
                    records.add(record);
                    bodies.add(record.readAllBytes());
                }
            }
        }
        assertEquals(2, records.size());
        assertNotNull(metadataId);
        for (ArchiveRecord record : records) {
            assertEquals(metadataId, record.getHeader().getHeaderValue(HEADER_KEY_CONCURRENT_TO));
        }
        assertEquals("urn:text:https://example.org/", records.get(0).getHeader().getUrl());
        assertEquals("text/plain; charset=utf-8", records.get(0).getHeader().getMimetype());
        assertEquals("sha1:VL2MMHO4YXUKFWV63YHTWSBM3GXKSQ2N",
                records.get(0).getHeader().getHeaderValue(HEADER_KEY_PAYLOAD_DIGEST));
        assertArrayEquals(text, bodies.get(0));
        assertEquals("urn:view:https://example.org/", records.get(1).getHeader().getUrl());
        assertEquals("image/png", records.get(1).getHeader().getMimetype());
        assertArrayEquals(image, bodies.get(1));
    }

    public static WARCWriterChainProcessor makeTestWARCWriterChainProcessor(Path tempDir)
            throws IOException {
        File tmp = tempDir.toFile();
        tmp = new File(tmp, WARCWriterChainProcessorTest.class.getSimpleName());
        FileUtils.ensureWriteableDirectory(tmp);

        WARCWriterChainProcessor result = new WARCWriterChainProcessor();
        result.setDirectory(new ConfigPath("test", tmp.getAbsolutePath()));
        result.setServerCache(new DefaultServerCache());
        CrawlMetadata metadata = new CrawlMetadata();
        metadata.afterPropertiesSet();
        result.setMetadataProvider(metadata);
        return result;
    }
}
