/*
 *  This file is part of the Heritrix web crawler (crawler.archive.org).
 *
 *  Licensed to the Internet Archive (IA) by one or more individual
 *  contributors.
 *
 *  The IA licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.archive.modules.warc;

import org.archive.format.warc.WARCConstants.WARCRecordType;
import org.archive.io.warc.WARCRecordInfo;
import org.archive.modules.AttachedResource;
import org.archive.modules.CrawlURI;
import org.archive.util.ArchiveUtils;
import org.archive.util.Base32;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

import static org.archive.format.warc.WARCConstants.HEADER_KEY_CONCURRENT_TO;
import static org.archive.format.warc.WARCConstants.HEADER_KEY_PAYLOAD_DIGEST;

/**
 * Writes the resources that behaviors capture from a page, as resource records with URIs like
 * {@code urn:view:https://example.org/}.
 */
public class AttachedResourceRecordBuilder extends BaseWARCRecordBuilder {

    @Override
    public boolean shouldBuildRecord(CrawlURI curi) {
        return !curi.getAttachedResources().isEmpty();
    }

    @Override
    public WARCRecordInfo buildRecord(CrawlURI curi, URI concurrentTo) {
        throw new UnsupportedOperationException("use buildRecords");
    }

    @Override
    public List<WARCRecordInfo> buildRecords(CrawlURI curi, URI concurrentTo) {
        String timestamp = ArchiveUtils.getLog14Date(curi.getFetchBeginTime());
        var records = new ArrayList<WARCRecordInfo>();
        for (AttachedResource resource : curi.getAttachedResources()) {
            WARCRecordInfo record = new WARCRecordInfo();
            record.setType(WARCRecordType.resource);
            record.setRecordId(generateRecordID());
            if (concurrentTo != null) {
                record.addExtraHeader(HEADER_KEY_CONCURRENT_TO, "<" + concurrentTo + ">");
            }
            record.setUrl(resource.uriPrefix() + curi.getURI());
            record.setCreate14DigitDate(timestamp);
            record.setMimetype(resource.contentType());
            record.addExtraHeader(HEADER_KEY_PAYLOAD_DIGEST, "sha1:" + sha1(resource.body()));
            record.setContentStream(new ByteArrayInputStream(resource.body()));
            record.setContentLength((long) resource.body().length);
            record.setEnforceLength(true);
            records.add(record);
        }
        return records;
    }

    private static String sha1(byte[] body) {
        try {
            return Base32.encode(MessageDigest.getInstance("SHA-1").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
