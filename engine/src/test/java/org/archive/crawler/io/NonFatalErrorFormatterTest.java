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
package org.archive.crawler.io;

import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.archive.modules.CrawlURI;
import org.archive.net.UURIFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NonFatalErrorFormatterTest {

    @Test
    public void testPreformatThenFormatLogsTraceOnce() throws Exception {
        NonFatalErrorFormatter formatter = new NonFatalErrorFormatter(false);
        String uri = "http://example.com/protected";
        LogRecord record = newRecord(uri, new IOException("unauthorized response"));

        String formatted;
        try {
            formatter.preformat(record);
            formatted = formatter.format(record);
        } finally {
            formatter.clear();
        }

        assertTrue(formatted.contains(uri));
        assertEquals(1, countOccurrences(formatted, "java.io.IOException: unauthorized response"));
        assertEquals(1, countOccurrences(
                formatted, "NonFatalErrorFormatterTest.testPreformatThenFormatLogsTraceOnce"));
    }

    @Test
    public void testFormatWithoutPreformatLogsTraceOnce() throws Exception {
        NonFatalErrorFormatter formatter = new NonFatalErrorFormatter(false);
        String uri = "http://example.com/direct";
        LogRecord record = newRecord(uri, new IOException("direct failure"));

        String formatted = formatter.format(record);

        assertTrue(formatted.contains(uri));
        assertEquals(1, countOccurrences(formatted, "java.io.IOException: direct failure"));
        assertEquals(1, countOccurrences(
                formatted, "NonFatalErrorFormatterTest.testFormatWithoutPreformatLogsTraceOnce"));
    }

    @Test
    public void testClearDropsCachedFormat() throws Exception {
        NonFatalErrorFormatter formatter = new NonFatalErrorFormatter(false);
        LogRecord first = newRecord("http://example.com/first", new IOException("first error"));
        LogRecord second = newRecord(
                "http://example.com/second", new IllegalStateException("second error"));

        formatter.preformat(first);
        formatter.clear();
        String formatted = formatter.format(second);

        assertFalse(formatted.contains("http://example.com/first"));
        assertFalse(formatted.contains("first error"));
        assertTrue(formatted.contains("http://example.com/second"));
        assertEquals(1, countOccurrences(
                formatted, "java.lang.IllegalStateException: second error"));
    }

    private static LogRecord newRecord(String uri, Throwable ex) throws Exception {
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance(uri));
        LogRecord record = new LogRecord(Level.WARNING, "non-fatal error");
        record.setParameters(new Object[] { curi, ex });
        return record;
    }

    private static int countOccurrences(String text, String target) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(target, index)) != -1) {
            count++;
            index += target.length();
        }
        return count;
    }
}
