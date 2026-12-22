package org.archive.crawler.restlet;

import org.archive.crawler.processor.BrowserProcessor;
import org.archive.modules.FetchChain;
import org.archive.modules.Processor;
import org.archive.modules.fetcher.FetchHTTP;
import org.archive.modules.fetcher.FetchHTTP2;
import org.archive.modules.index.BdbCaptureIndex;
import org.archive.spring.PathSharingContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.validation.Errors;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ProfileCrawlerBeansTest {
    private static final String DIR = "classpath:/org/archive/crawler/restlet/";

    @Test
    public void testXmlProfile() {
        testProfile(DIR + "profile-crawler-beans.cxml");
    }

    @Test
    public void testGroovyProfile() {
        testProfile(DIR + "profile-crawler-beans.groovy");
    }

    @Test
    public void testBrowserXmlProfile() {
        testProfile(DIR + "profile-browser-crawler-beans.cxml");
    }

    @Test
    public void testBrowserGroovyProfile() {
        testProfile(DIR + "profile-browser-crawler-beans.groovy");
    }

    /**
     * The browser profiles should have the same beans as the default ones, apart from those
     * needed for browser-based crawling.
     */
    @ParameterizedTest
    @ValueSource(strings = {"cxml", "groovy"})
    public void testBrowserProfileMatchesDefault(String extension) {
        try (var defaults = new PathSharingContext(DIR + "profile-crawler-beans." + extension);
             var browser = new PathSharingContext(
                     DIR + "profile-browser-crawler-beans." + extension)) {
            Map<String, Class<?>> expectedBeans = beanTypes(defaults);
            expectedBeans.put("fetchHttp", FetchHTTP2.class);
            expectedBeans.put("browser", BrowserProcessor.class);
            expectedBeans.put("captureIndex", BdbCaptureIndex.class);
            assertEquals(expectedBeans, beanTypes(browser));

            List<Class<?>> expectedChain = fetchChain(defaults);
            expectedChain.replaceAll(type -> type == FetchHTTP.class ? FetchHTTP2.class : type);
            expectedChain.add(BrowserProcessor.class);
            assertEquals(expectedChain, fetchChain(browser));
        }
    }

    private static Map<String, Class<?>> beanTypes(PathSharingContext context) {
        Map<String, Class<?>> types = new TreeMap<>();
        for (String name : context.getBeanDefinitionNames()) {
            types.put(name, context.getType(name));
        }
        return types;
    }

    private static List<Class<?>> fetchChain(PathSharingContext context) {
        List<Class<?>> types = new ArrayList<>();
        for (Processor processor : context.getBean(FetchChain.class).getProcessors()) {
            types.add(processor.getClass());
        }
        return types;
    }

    private static void testProfile(String location) {
        String profile = location.substring(location.lastIndexOf('/') + 1);
        try (var context = new PathSharingContext(location)) {
            context.validate();
            HashMap<String, Errors> allErrors = context.getAllErrors();
            assertEquals(1, allErrors.size(), profile + " should have one bean with errors");
            Errors metadataErrors = allErrors.get("metadata");
            assertEquals(1, metadataErrors.getErrorCount(), profile + " Metadata bean should have one error");
            assertTrue(metadataErrors.getAllErrors().get(0).toString().contains("ENTER_AN_URL_WITH_YOUR_CONTACT_INFO"),
                    profile + " should have the operator contact info error");
        }
    }
}
