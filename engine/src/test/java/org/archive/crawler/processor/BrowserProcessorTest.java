package org.archive.crawler.processor;

import com.sun.net.httpserver.HttpServer;
import org.archive.bdb.BdbModule;
import org.archive.crawler.framework.CrawlController;
import org.archive.modules.*;
import org.archive.modules.behaviors.PaginationBehavior;
import org.archive.modules.behaviors.SaveDomBehavior;
import org.archive.modules.behaviors.SaveTextBehavior;
import org.archive.modules.behaviors.ScreenshotBehavior;
import org.archive.modules.behaviors.ScriptBehavior;
import org.archive.modules.behaviors.ScrollDownBehavior;
import org.archive.modules.behaviors.ScrollToTopBehavior;
import org.archive.modules.extractor.LinkContext;
import org.archive.modules.fetcher.DefaultServerCache;
import org.archive.modules.fetcher.FetchHTTP2;
import org.archive.modules.index.BdbCaptureIndex;
import org.archive.modules.writer.WARCWriterChainProcessor;
import org.archive.net.UURIFactory;
import org.archive.spring.ConfigPath;
import org.archive.spring.ConfigString;
import org.archive.spring.KeyedProperties;
import org.archive.url.URIException;
import org.archive.util.Recorder;
import org.eclipse.jetty.proxy.ProxyHandler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import static java.lang.System.Logger.Level.DEBUG;
import static org.archive.modules.fetcher.FetchErrors.LENGTH_TRUNC;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "runBrowserTests", matches = "true")
class BrowserProcessorTest {
    private static final System.Logger logger = System.getLogger(BrowserProcessorTest.class.getName());
    private static final String JSON_POST_BODY = "{\"event\":\"browser-subresource\",\"count\":3}";

    private static HttpServer httpServer;
    private static FetchHTTP2 fetcher;
    private static BrowserProcessor browserProcessor;
    private static String baseUrl;
    private static volatile int serverRequests;
    private static ArrayList<CrawlURI> subrequests;
    private static final List<String> rangeHeaders = Collections.synchronizedList(new ArrayList<>());
    private final Set<Recorder> recorders = new HashSet<>();
    @TempDir
    static Path tempDir;

    @Test
    public void test() throws IOException, InterruptedException {
        CrawlURI crawlURI = newCrawlURI(baseUrl);
        fetcher.process(crawlURI);
        assertEquals(200, crawlURI.getFetchStatus());
        browserProcessor.innerProcess(crawlURI);

        String expectedUserAgent = fetcher.getUserAgentProvider().getUserAgent();

        var outLinks = new ArrayList<>(crawlURI.getOutLinks());
        assertEquals("/link", outLinks.get(0).getUURI().getPath());
        assertTrue(crawlURI.getAnnotations().contains("browser"));
        assertEquals(expectedUserAgent, crawlURI.getHttpResponseHeader("Reflected-User-Agent"));
        assertNotNull(crawlURI.getContentDigest());

        logger.log(DEBUG, "Subrequests: {0}", subrequests);
        var subrequestByPath = new HashMap<String,CrawlURI>();
        for (CrawlURI curi : subrequests) {
            subrequestByPath.put(curi.getUURI().getPath(), curi);
        }
        CrawlURI gzip = subrequestByPath.get("/gzip");
        assertNotNull(gzip);
        assertEquals("gzip", gzip.getRecorder().getContentEncoding());
        assertEquals("/*hello world*/", gzip.getRecorder().getContentReplayPrefixString(100));

        CrawlURI postJson = subrequestByPath.get("/post-json");
        assertNotNull(postJson);
        String postRequest = httpRequestString(postJson);
        assertTrue(postRequest.startsWith("POST /post-json HTTP/1.1\r\n"), postRequest);
        assertTrue(postRequest.toLowerCase(Locale.ROOT).contains("content-type: application/json\r\n"), postRequest);
        assertTrue(postRequest.endsWith("\r\n\r\n" + JSON_POST_BODY), postRequest);
        assertEquals(expectedUserAgent, postJson.getHttpResponseHeader("Reflected-User-Agent"));
        assertNotNull(postJson.getContentDigest());
    }

    @Test
    public void testFrame() throws IOException, InterruptedException {
        CrawlURI crawlURI = newCrawlURI(baseUrl + "iframe");
        fetcher.process(crawlURI);
        assertEquals(200, crawlURI.getFetchStatus());
        browserProcessor.innerProcess(crawlURI);

        var subrequestByPath = new HashMap<String,CrawlURI>();
        for (CrawlURI curi : subrequests) {
            subrequestByPath.put(curi.getUURI().getPath(), curi);
        }
        CrawlURI framed = subrequestByPath.get("/framed");
        assertNotNull(framed, "iframe document should have been recorded");
        assertEquals("iframe", framed.getViaContext().toString());
        CrawlURI image = subrequestByPath.get("/framed.jpg");
        assertNotNull(image, "image in the iframe should have been recorded");
        assertEquals(LinkContext.EMBED_MISC, image.getViaContext());
    }

    @Test
    public void testPaginationBehavior() throws IOException, InterruptedException {
        var defaultBehaviors = browserProcessor.getBehaviors();
        browserProcessor.setBehaviors(List.of(new PaginationBehavior()));
        try {
            CrawlURI crawlURI = newCrawlURI(baseUrl + "paginated");
            fetcher.process(crawlURI);
            assertEquals(200, crawlURI.getFetchStatus());
            browserProcessor.innerProcess(crawlURI);

            var paths = new HashSet<String>();
            for (CrawlURI link : crawlURI.getOutLinks()) {
                paths.add(link.getUURI().getPath());
            }
            assertEquals(Set.of("/item1", "/item2", "/item3"), paths,
                    "should have extracted the links from every page of the pagination");
        } finally {
            browserProcessor.setBehaviors(defaultBehaviors);
        }
    }

    @Test
    public void testScreenshots() throws IOException, InterruptedException {
        var defaultBehaviors = browserProcessor.getBehaviors();
        var thumbnail = screenshot("urn:thumbnail:");
        thumbnail.setScaleToWidth(640);
        thumbnail.setFormat(ScreenshotBehavior.Format.JPEG);
        var fullPage = screenshot("urn:fullPage:");
        fullPage.setFullPage(true);
        fullPage.setMaxPageHeight(2000);
        var fullPageJpeg = screenshot("urn:fullPageJpeg:");
        fullPageJpeg.setFullPage(true);
        fullPageJpeg.setMaxPageHeight(2000);
        fullPageJpeg.setFormat(ScreenshotBehavior.Format.JPEG);
        browserProcessor.setBehaviors(List.of(new ScreenshotBehavior(), thumbnail, fullPage,
                fullPageJpeg, new ScrollDownBehavior(), screenshot("urn:scrolled:"),
                new ScrollToTopBehavior(), screenshot("urn:viewFinal:")));
        browserProcessor.setViewportWidth(1280);
        browserProcessor.setViewportHeight(720);
        try {
            CrawlURI crawlURI = newCrawlURI(baseUrl + "screenshot");
            fetcher.process(crawlURI);
            assertEquals(200, crawlURI.getFetchStatus());
            browserProcessor.innerProcess(crawlURI);

            var bodies = new HashMap<String, byte[]>();
            for (AttachedResource resource : crawlURI.getAttachedResources()) {
                bodies.put(resource.uriPrefix(), resource.body());
            }
            assertEquals(Set.of("urn:view:", "urn:thumbnail:", "urn:fullPage:", "urn:fullPageJpeg:",
                    "urn:scrolled:", "urn:viewFinal:"), bodies.keySet());
            assertImage("png", 1280, 720, bodies.get("urn:view:"));
            assertImage("JPEG", 640, 360, bodies.get("urn:thumbnail:"));
            // should be cut off at the maximum height
            assertImage("png", 1280, 2000, bodies.get("urn:fullPage:"));
            assertImage("JPEG", 1280, 2000, bodies.get("urn:fullPageJpeg:"));
            assertFalse(Arrays.equals(bodies.get("urn:view:"), bodies.get("urn:scrolled:")),
                    "scrolling down should change the view");
            assertArrayEquals(bodies.get("urn:view:"), bodies.get("urn:viewFinal:"),
                    "scrolling back to the top should restore the view");
        } finally {
            browserProcessor.setBehaviors(defaultBehaviors);
            browserProcessor.setViewportWidth(1920);
            browserProcessor.setViewportHeight(1080);
        }
    }

    @Test
    public void testSaveTextAndDom() throws IOException, InterruptedException {
        var defaultBehaviors = browserProcessor.getBehaviors();
        var customText = new SaveTextBehavior();
        customText.setUriPrefix("urn:custom:");
        customText.setExcludeSelector("p, details");
        browserProcessor.setBehaviors(List.of(new SaveTextBehavior(), new SaveDomBehavior(),
                customText));
        try {
            CrawlURI crawlURI = newCrawlURI(baseUrl + "components");
            fetcher.process(crawlURI);
            assertEquals(200, crawlURI.getFetchStatus());
            browserProcessor.innerProcess(crawlURI);

            var resources = crawlURI.getAttachedResources();
            assertEquals(List.of("urn:text:", "urn:dom:", "urn:custom:"),
                    resources.stream().map(AttachedResource::uriPrefix).toList());
            assertEquals("""
                    caf\u00e9
                    outer slotted shadow
                    fallback
                    inner shadow
                    line one
                    line two
                    shown
                    summary
                    details""", new String(resources.get(0).body(), StandardCharsets.UTF_8));
            assertEquals("menu\nmenu",
                    new String(resources.get(2).body(), StandardCharsets.UTF_8));
            String html = new String(resources.get(1).body(), StandardCharsets.UTF_8);
            assertTrue(html.startsWith("<!DOCTYPE html>\n<html lang=\"fr\"><head>"), html);
            assertTrue(html.endsWith("</body></html>"), html);
            assertTrue(html.contains("<p>caf\u00e9</p>"), html);
            assertTrue(html.contains("<template shadowrootmode=\"open\"><p>inner shadow</p>"), html);
            assertTrue(html.contains("<template shadowrootmode=\"closed\""), html);
        } finally {
            browserProcessor.setBehaviors(defaultBehaviors);
        }
    }

    @Test
    public void testSheetEnablesBehavior() throws IOException, InterruptedException {
        var defaultBehaviors = browserProcessor.getBehaviors();
        var saveText = new SaveTextBehavior();
        saveText.setEnabled(false);
        saveText.getKeyedProperties().addExternalPath("saveText");
        browserProcessor.setBehaviors(List.of(saveText));
        try {
            CrawlURI normal = newCrawlURI(baseUrl + "components");
            fetcher.process(normal);
            browserProcessor.innerProcess(normal);
            assertEquals(List.of(), normal.getAttachedResources());

            CrawlURI overridden = newCrawlURI(baseUrl + "components");
            overridden.setOverlayMapsSource(name -> Map.of("saveText.enabled", true,
                    "saveText.excludeSelector", "p, details"));
            overridden.getOverlayNames().add("sheet");
            fetcher.process(overridden);
            KeyedProperties.withOverridesDo(overridden,
                    () -> browserProcessor.innerProcess(overridden));
            assertEquals("menu\nmenu", new String(
                    overridden.getAttachedResources().get(0).body(), StandardCharsets.UTF_8));
        } finally {
            browserProcessor.setBehaviors(defaultBehaviors);
        }
    }

    @Test
    public void testScriptBehavior() throws IOException, InterruptedException {
        var defaultBehaviors = browserProcessor.getBehaviors();
        var inPage = script("log(pageVariable); // comment");
        inPage.setSandbox(false);
        String sleep = "await new Promise(resolve => setTimeout(resolve, 60000));";
        var slow = script("document.body.append('slow ');" + sleep);
        slow.setTimeout(500);
        var slowInPage = script("log('slow in page');" + sleep);
        slowInPage.setSandbox(false);
        slowInPage.setTimeout(500);
        browserProcessor.setBehaviors(List.of(
                script("await new Promise(resolve => setTimeout(resolve, 100));"
                        + "document.body.append(typeof log + ' '); // comment"),
                script("throw new Error('oops')"),
                slow, inPage, slowInPage,
                script("document.body.append('last')"), new SaveTextBehavior()));
        try {
            CrawlURI crawlURI = newCrawlURI(baseUrl + "script");
            fetcher.process(crawlURI);
            browserProcessor.innerProcess(crawlURI);
            assertEquals("undefined slow\npage variable\nslow in page\nlast", new String(
                    crawlURI.getAttachedResources().get(0).body(), StandardCharsets.UTF_8));
        } finally {
            browserProcessor.setBehaviors(defaultBehaviors);
        }
    }

    private static ScriptBehavior script(String script) {
        var behavior = new ScriptBehavior();
        behavior.setScript(new ConfigString(script));
        return behavior;
    }

    private static ScreenshotBehavior screenshot(String uriPrefix) {
        var behavior = new ScreenshotBehavior();
        behavior.setUriPrefix(uriPrefix);
        return behavior;
    }

    private static void assertImage(String format, int width, int height, byte[] body)
            throws IOException {
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(body))) {
            var reader = ImageIO.getImageReaders(in).next();
            reader.setInput(in);
            assertEquals(format, reader.getFormatName());
            assertEquals(width, reader.getWidth(0));
            assertEquals(height, reader.getHeight(0));
            reader.dispose();
        }
    }

    @Test
    public void testRangeRequests() throws IOException, InterruptedException {
        var defaultBehaviors = browserProcessor.getBehaviors();
        var results = new ArrayList<Object>();
        browserProcessor.setBehaviors(List.of(page -> results.add(page.eval("""
                async () => {
                    const responses = [];
                    for (const range of ['bytes=0-3', 'bytes=6-']) {
                        const r = await fetch('/range.bin', {headers: {Range: range}, cache: 'no-store'});
                        responses.push(r.status + ' ' + r.headers.get('Content-Range') + ' ' + await r.text());
                    }
                    return responses;
                }"""))));
        rangeHeaders.clear();
        try {
            CrawlURI crawlURI = newCrawlURI(baseUrl + "paginated");
            fetcher.process(crawlURI);
            assertEquals(200, crawlURI.getFetchStatus());
            browserProcessor.innerProcess(crawlURI);

            assertEquals(List.of(List.of("206 bytes 0-3/10 0123", "206 bytes 6-9/10 6789")), results);
            assertEquals(List.of("null", "bytes=6-"), rangeHeaders,
                    "a range from the start should be fetched whole, others passed through");
            List<CrawlURI> recorded = subrequests.stream()
                    .filter(curi -> curi.getURI().equals(baseUrl + "range.bin")).toList();
            assertEquals(1, recorded.size(), "only the whole resource should be recorded");
            assertEquals(200, recorded.get(0).getFetchStatus());
            assertEquals(10, recorded.get(0).getContentLength());
            assertTrue(crawlURI.getOutLinks().stream()
                            .anyMatch(link -> link.getURI().equals(baseUrl + "range.bin")),
                    "the passed through resource should be queued");
        } finally {
            browserProcessor.setBehaviors(defaultBehaviors);
        }
    }

    @Test
    public void testBrowserRestart() throws IOException, InterruptedException {
        int restartsBefore = browserProcessor.pool.get(0).restarts;
        browserProcessor.pool.get(0).driver.close(); // simulate the browser dying

        CrawlURI crawlURI = newCrawlURI(baseUrl);
        fetcher.process(crawlURI);
        assertEquals(200, crawlURI.getFetchStatus());
        browserProcessor.innerProcess(crawlURI);

        assertEquals(restartsBefore + 1, browserProcessor.pool.get(0).restarts,
                "browser should have been restarted");
        assertTrue(crawlURI.getAnnotations().contains("browser"),
                "page should have been visited by the restarted browser");
    }

    @Test
    public void testUnresponsiveBrowserRestart() throws IOException, InterruptedException {
        var processor = newBrowserProcessor("unresponsive", List.of("local"));
        processor.start();
        try {
            ProcessHandle browserProcess = browserProcess("unresponsive", 0);
            processor.setBehaviors(List.of(page -> {
                if (browserProcess.isAlive()) {
                    processor.pool.get(0).driver.setCommandTimeout(Duration.ofSeconds(2));
                    suspend(browserProcess);
                    page.eval("() => 1");
                }
            }));

            CrawlURI crawlURI = visit(processor, null);
            assertTrue(crawlURI.getAnnotations().contains("browser"),
                    "page should have been visited by the restarted browser");
            assertEquals(1, processor.pool.get(0).restarts);
            assertFalse(browserProcess.isAlive(), "suspended browser should have been killed");
        } finally {
            processor.stop();
        }
    }

    @Test
    public void testIdleBrowserIsClosedAndRelaunched() throws Exception {
        var processor = newBrowserProcessor("idle", List.of("local"));
        processor.setBrowserIdleTimeoutSeconds(1);
        processor.start();
        try {
            browserProcess("idle", 0).onExit().get(10, TimeUnit.SECONDS);
            assertEquals(BrowserProcessor.Browser.State.IDLE, processor.pool.get(0).state);

            CrawlURI crawlURI = visit(processor, null);
            assertTrue(crawlURI.getAnnotations().contains("browser"),
                    "page should have been visited by the relaunched browser");
            assertEquals(0, processor.pool.get(0).restarts);
            assertNull(processor.pool.get(0).lastFailure);
        } finally {
            processor.stop();
        }
    }

    private static ProcessHandle browserProcess(String processorName, int browserId) {
        String profileDir = tempDir.resolve(processorName + "/profile-" + browserId).toString();
        return ProcessHandle.current().children()
                .filter(p -> p.info().commandLine().orElse("").contains(profileDir))
                .findFirst().orElseThrow();
    }

    private static void suspend(ProcessHandle process) {
        var command = new ArrayList<>(List.of("kill", "-STOP", String.valueOf(process.pid())));
        process.descendants().forEach(p -> command.add(String.valueOf(p.pid())));
        try {
            assertEquals(0, new ProcessBuilder(command).start().waitFor());
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void testSeveralBrowsers() throws IOException, InterruptedException {
        var processor = newBrowserProcessor("several", List.of("local", "local"));
        processor.setMinBrowsers(2);
        processor.start();
        try {
            // queue keys "b" and "a" hash to browsers 0 and 1
            visit(processor, "b");
            visit(processor, "a");
            assertEquals(1, processor.pool.get(0).pagesVisited);
            assertEquals(1, processor.pool.get(1).pagesVisited);

            processor.pool.get(1).driver.close(); // simulate the browser dying
            CrawlURI crawlURI = visit(processor, "a");
            assertTrue(crawlURI.getAnnotations().contains("browser"),
                    "page should have been visited after the restart");
            awaitUp(processor, 1);
            assertEquals(0, processor.pool.get(0).restarts);
            assertEquals(1, processor.pool.get(1).restarts);
        } finally {
            processor.stop();
        }
    }

    @Test
    public void testStartWithBrowserThatFailsToLaunch() throws IOException, InterruptedException {
        preventLaunch("one-fails", 1);
        var processor = newBrowserProcessor("one-fails", List.of("local", "local"));
        processor.start();
        try {
            assertEquals(BrowserProcessor.Browser.State.UP, processor.pool.get(0).state);
            assertEquals(BrowserProcessor.Browser.State.DOWN, processor.pool.get(1).state);
            String report = processor.report();
            assertTrue(report.contains("Browser 1: down") && report.contains("FileAlreadyExistsException"), report);

            CrawlURI crawlURI = visit(processor, "a"); // hashes to browser 1
            assertTrue(crawlURI.getAnnotations().contains("browser"));
            assertEquals(1, processor.pool.get(0).pagesVisited);
        } finally {
            processor.stop();
        }
    }

    @Test
    public void testStartFailsIfNoBrowserLaunches() throws IOException {
        preventLaunch("none-start", 0);
        preventLaunch("none-start", 1);
        var processor = newBrowserProcessor("none-start", List.of("local", "local"));
        assertThrows(IllegalStateException.class, processor::start);
        assertFalse(processor.isRunning());
    }

    @Test
    public void testBrowserBeanOverrides() {
        var failing = new LocalBrowser();
        failing.setExecutable("/nonexistent/firefox");
        var narrow = new LocalBrowser();
        narrow.setConcurrency(1);
        var processor = newBrowserProcessor("overrides", List.of(failing, narrow, "local"));
        processor.start();
        try {
            assertEquals(BrowserProcessor.Browser.State.DOWN, processor.pool.get(0).state);
            assertTrue(processor.pool.get(0).lastFailure.contains("/nonexistent/firefox"),
                    processor.pool.get(0).lastFailure);
            assertEquals(1, processor.pool.get(1).concurrency());
            assertEquals(processor.getConcurrency(), processor.pool.get(2).concurrency());
        } finally {
            processor.stop();
        }
    }

    @Test
    public void testRejectsUnsupportedBrowser() {
        for (String browser : List.of("remote", "ssh:host", "ftp://user:secret@host", "http://user:secret@host/ x")) {
            var processor = newBrowserProcessor("unsupported", List.of(browser));
            var e = assertThrows(IllegalArgumentException.class, processor::start, browser);
            assertFalse(e.getMessage().contains("secret"), e.getMessage());
        }
    }

    @Test
    public void testGridCredentialsInUri() {
        var grid = new GridBrowser();
        grid.setUri("https://us%40er:p%3Ass:word@grid:4444/wd/hub");
        assertEquals("us@er", grid.getUsername());
        assertEquals("p:ss:word", grid.getPassword());
        assertEquals("https://grid:4444/wd/hub", grid.getUri());
    }

    /**
     * Run with e.g. {@code -DgridUrl=http://localhost:4444 -DgridProxyHost=host.docker.internal}, and
     * {@code -DgridAllowedAddresses=} the Grid nodes' addresses unless their requests arrive from loopback.
     * {@code -DgridBrowserName=chrome} or {@code firefox} asks for that browser.
     */
    @Test
    @EnabledIfSystemProperty(named = "gridUrl", matches = ".+")
    public void testGrid() throws IOException, InterruptedException {
        var grid = new GridBrowser();
        grid.setUri(System.getProperty("gridUrl"));
        grid.setBrowserName(System.getProperty("gridBrowserName"));
        var processor = newBrowserProcessor("grid", List.of(grid));
        processor.setProxyBindAddress("0.0.0.0");
        processor.setProxyHost(System.getProperty("gridProxyHost"));
        String allowedAddresses = System.getProperty("gridAllowedAddresses");
        if (allowedAddresses != null) processor.setProxyAllowedAddresses(List.of(allowedAddresses.split(",")));
        processor.start();
        try {
            CrawlURI crawlURI = visit(processor, null);
            assertTrue(crawlURI.getAnnotations().contains("browser"));
            assertEquals("/link", crawlURI.getOutLinks().iterator().next().getUURI().getPath());
            var paths = new HashSet<String>();
            for (CrawlURI curi : subrequests) paths.add(curi.getUURI().getPath());
            assertTrue(paths.containsAll(Set.of("/style.css", "/gzip", "/post-json")), paths.toString());
        } finally {
            processor.stop();
        }
    }

    @Test
    public void testReplayFromCaptureIndex() throws Exception {
        var bdb = new BdbModule();
        bdb.setDir(new ConfigPath("bdb", tempDir.resolve("replay-bdb").toString()));
        bdb.start();
        var index = new BdbCaptureIndex();
        index.setBdbModule(bdb);
        index.start();
        var writer = new WARCWriterChainProcessor();
        writer.setDirectory(new ConfigPath("warcs", tempDir.resolve("replay-warcs").toString()));
        writer.setServerCache(new DefaultServerCache());
        var metadata = new CrawlMetadata();
        metadata.afterPropertiesSet();
        writer.setMetadataProvider(metadata);
        writer.setCaptureIndex(index);
        writer.start();

        // two browsers, so the second page is loaded with a cold cache
        var processor = newBrowserProcessor("replay", List.of("local", "local"));
        processor.setMinBrowsers(2);
        processor.setCaptureIndex(index);
        var dispositionChain = processor.crawlController.getDispositionChain();
        var dispositionProcessors = new ArrayList<Processor>(List.of(writer));
        dispositionProcessors.addAll(dispositionChain.getProcessors());
        dispositionChain.setProcessors(dispositionProcessors);
        var results = new ArrayList<List<Object>>();
        processor.setBehaviors(List.of(page -> results.add(List.of(
                page.eval("() => getComputedStyle(document.body).color"),
                page.eval("() => fetch('/gzip').then(r => r.text())"),
                page.eval("""
                        async () => {
                            await fetch('/range.bin', {headers: {Range: 'bytes=0-'}}).then(r => r.text());
                            const r = await fetch('/range.bin', {headers: {Range: 'bytes=2-4'}, cache: 'no-store'});
                            return r.status + ' ' + r.headers.get('Content-Range') + ' ' + await r.text();
                        }""")))));
        processor.start();
        try {
            visit(processor, "b"); // browser 0
            Set<String> recordedPaths = new HashSet<>();
            for (CrawlURI curi : subrequests) recordedPaths.add(curi.getUURI().getPath());
            assertTrue(recordedPaths.containsAll(Set.of("/style.css", "/gzip", "/range.bin")),
                    recordedPaths.toString());
            long replayedBefore = processor.subresourcesReplayed.get();

            subrequests.clear();
            rangeHeaders.clear();
            visit(processor, "a"); // browser 1
            Set<String> fetchedPaths = new HashSet<>();
            for (CrawlURI curi : subrequests) fetchedPaths.add(curi.getUURI().getPath());
            assertFalse(fetchedPaths.contains("/style.css"), fetchedPaths.toString());
            assertFalse(fetchedPaths.contains("/gzip"), fetchedPaths.toString());
            assertFalse(fetchedPaths.contains("/range.bin"), fetchedPaths.toString());
            assertEquals(List.of(), rangeHeaders, "range requests should be replayed");
            assertTrue(fetchedPaths.contains("/post-json"), "POST requests shouldn't be replayed");
            assertTrue(processor.subresourcesReplayed.get() >= replayedBefore + 2);
            assertEquals(results.get(0), results.get(1), "replayed page should look the same");
            assertEquals(List.of("rgb(255, 0, 0)", "/*hello world*/", "206 bytes 2-4/10 234"),
                    results.get(1));
        } finally {
            processor.stop();
            writer.stop();
            index.stop();
            bdb.close();
        }
    }

    private static void awaitUp(BrowserProcessor processor, int browserId) throws InterruptedException {
        synchronized (processor.tabsLock) {
            while (processor.pool.get(browserId).state != BrowserProcessor.Browser.State.UP) {
                processor.tabsLock.wait();
            }
        }
    }

    /**
     * Puts a file where the browser's profile directory should be so launching it fails.
     */
    private static void preventLaunch(String processorName, int browserId) throws IOException {
        Path scratchDir = Files.createDirectories(tempDir.resolve(processorName));
        Files.createFile(scratchDir.resolve("profile-" + browserId));
    }

    @Test
    public void testDownload() throws IOException, InterruptedException {
        CrawlURI crawlURI = newCrawlURI(baseUrl + "download.bin");
        fetcher.process(crawlURI);
        assertEquals(200, crawlURI.getFetchStatus());
        assertFalse(browserProcessor.shouldProcess(crawlURI), "content-disposition header should skip processing");

        // force processing anyway to test the behavior for other download reasons (e.g. non-HTML)
        browserProcessor.innerProcess(crawlURI);
        assertFalse(crawlURI.getAnnotations().contains("browser"), "navigation should have aborted");
    }

    @Test
    public void testSkipsPrerequisites() throws IOException, InterruptedException {
        CrawlURI crawlURI = newCrawlURI(baseUrl);
        fetcher.process(crawlURI);
        assertEquals(200, crawlURI.getFetchStatus());
        assertTrue(browserProcessor.shouldProcess(crawlURI));

        crawlURI.setPrerequisite(true);
        assertFalse(browserProcessor.shouldProcess(crawlURI));
    }

    @Test
    public void testTruncation() throws IOException, InterruptedException {
        fetcher.setMaxLengthBytes(10_000);
        try {
            CrawlURI crawlURI = newCrawlURI(baseUrl + "truncation");
            fetcher.process(crawlURI);
            assertEquals(200, crawlURI.getFetchStatus());
            browserProcessor.innerProcess(crawlURI);

            var subrequestByPath = new HashMap<String,CrawlURI>();
            for (CrawlURI curi : subrequests) {
                subrequestByPath.put(curi.getUURI().getPath(), curi);
            }
            CrawlURI large = subrequestByPath.get("/large.bin");
            assertNotNull(large, "oversized subresource should still have been recorded");
            assertTrue(large.getAnnotations().contains(LENGTH_TRUNC),
                    "oversized subresource should be annotated as length-truncated: " + large.getAnnotations());
            assertTrue(large.isSuccess(),
                    "truncated subresource should still be a successful fetch, was status " + large.getFetchStatus());
        } finally {
            fetcher.setMaxLengthBytes(0L); // restore default (no limit)
        }
    }

    @Test
    public void testHttpProxy() throws Exception {
        InetAddress localhost = Inet4Address.getLoopbackAddress();
        Server proxyServer = new Server(new InetSocketAddress(localhost, 0));
        proxyServer.setHandler(new ProxyHandler.Forward());
        proxyServer.start();
        try {
            fetcher.setHttpProxyHost(localhost.getHostAddress());
            fetcher.setHttpProxyPort(((ServerConnector)proxyServer.getConnectors()[0]).getLocalPort());

            CrawlURI crawlURI = newCrawlURI(baseUrl);
            fetcher.process(crawlURI);
            assertEquals(200, crawlURI.getFetchStatus());
            browserProcessor.innerProcess(crawlURI);

            var outLinks = new ArrayList<>(crawlURI.getOutLinks());
            assertEquals("/link", outLinks.get(0).getUURI().getPath());
            assertTrue(crawlURI.getAnnotations().contains("browser"));
            assertEquals("true", crawlURI.getHttpResponseHeader("Used-Proxy"));
            var subrequestByPath = new HashMap<String,CrawlURI>();
            for (CrawlURI curi : subrequests) {
                subrequestByPath.put(curi.getUURI().getPath(), curi);
            }
            assertEquals("true", subrequestByPath.get("/style.css").getHttpResponseHeader("Used-Proxy"));

            logger.log(DEBUG, "Subrequests: {0}", subrequests);
        } finally {
            fetcher.getKeyedProperties().remove("httpProxyHost");
            fetcher.getKeyedProperties().remove("httpProxyPort");
            proxyServer.stop();
        }
    }

    @Test
    public void testProxyRejectsRequestWithoutPage() throws IOException {
        int requestsBefore = serverRequests;
        try (var socket = new Socket(InetAddress.getLoopbackAddress(), browserProcessor.proxy.getPort())) {
            socket.getOutputStream().write(("GET " + baseUrl + " HTTP/1.0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
            assertTrue(response.startsWith("HTTP/1.1 403 "), response);
            assertTrue(response.endsWith("Missing or invalid Heritrix-Request-ID header\n"), response);
        }
        assertEquals(requestsBefore, serverRequests, "request should not have been forwarded");
    }

    private CrawlURI visit(BrowserProcessor processor, String queueKey) throws IOException, InterruptedException {
        CrawlURI crawlURI = newCrawlURI(baseUrl);
        crawlURI.setClassKey(queueKey);
        fetcher.process(crawlURI);
        assertEquals(200, crawlURI.getFetchStatus());
        processor.innerProcess(crawlURI);
        return crawlURI;
    }

    private CrawlURI newCrawlURI(String uri) throws URIException {
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance(uri));
        Recorder recorder = new Recorder(tempDir.toFile(), "fetcher");
        recorders.add(recorder);
        curi.setRecorder(recorder);
        return curi;
    }

    private static String httpRequestString(CrawlURI curi) throws IOException {
        return new String(curi.getRecorder().getRecordedOutput().getReplayInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
    }

    @AfterEach
    void tearDown() {
        subrequests.clear();
        for (Recorder recorder : recorders) {
            recorder.cleanup();
        }
    }

    @BeforeAll
    static void setUpAll() throws Exception {
        startHttpServer();
        startProcessors();
    }

    static void startHttpServer() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), -1);
        httpServer.createContext("/", exchange -> {
            logger.log(DEBUG, "Server received request: {0} {1}",  exchange.getRequestMethod(), exchange.getRequestURI());
            serverRequests++;
            String userAgent = exchange.getRequestHeaders().getFirst("User-Agent");
            if (userAgent != null) exchange.getResponseHeaders().add("Reflected-User-Agent", userAgent);
            String contentType = "text/html";
            int status = 200;
            String body = "";
            switch (exchange.getRequestURI().getPath()) {
                case "/" -> body = """
                        <link href=style.css rel=stylesheet>
                        <link href=gzip rel=stylesheet>
                        <a href="/link">link</a>
                        <img src=img.jpg>
                        <script>
                            // synchronous so the page doesn't finish loading before the POST
                            const xhr = new XMLHttpRequest();
                            xhr.open('POST', '/post-json', false);
                            xhr.setRequestHeader('Content-Type', 'application/json');
                            xhr.send('%s');
                        </script>
                        """.formatted(JSON_POST_BODY);
                case "/style.css" -> {
                    body = "body { color: red; background: url(bg.jpg); }";
                    contentType = "text/css";
                }
                case "/post-json" -> {
                    assertEquals("POST", exchange.getRequestMethod());
                    assertEquals(JSON_POST_BODY, new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8));
                    body = "{\"ok\":true}";
                    contentType = "application/json";
                }
                case "/paginated" -> body = """
                        <div id=items><a href="/item1">item</a></div>
                        <button id=next title="Next" onclick="nextPage()">Next</button>
                        <script>
                            let page = 1;
                            function nextPage() {
                                page++;
                                document.getElementById('items').innerHTML =
                                    '<a href="/item' + page + '">item</a>';
                                if (page >= 3) document.getElementById('next').disabled = true;
                            }
                        </script>""";
                case "/screenshot" -> body = """
                        <style>html { scroll-behavior: smooth }</style>
                        <p>top</p>
                        <p style="margin-top: 3000px">bottom</p>""";
                case "/script" -> {
                    // user scripts should still work when the page only allows its own
                    exchange.getResponseHeaders().add("Content-Security-Policy",
                            "script-src 'nonce-test'");
                    body = """
                            <!DOCTYPE html>
                            <script nonce=test>
                                const pageVariable = 'page variable';
                                function log(message) {
                                    const p = document.createElement('p');
                                    p.textContent = message;
                                    document.body.append(p);
                                }
                            </script>
                            <body>
                            """;
                }
                case "/components" -> body = """
                        <!DOCTYPE html>
                        <html lang=fr>
                        <div id=added></div>
                        <div hidden>hidden</div>
                        <div id=outer><b slot=used>slotted</b><b>unslotted</b></div>
                        <div hidden><div id=hiddenHost></div></div>
                        <div id=closed></div>
                        <p>line
                            <i> one</i><br>line two</p>
                        <p style="visibility: hidden">invisible
                            <span style="visibility: visible">shown</span></p>
                        <details><summary>summary</summary>details</details>
                        <video>video unsupported</video>
                        <nav>menu</nav>
                        <div role=navigation>menu</div>
                        <script>
                            document.getElementById('added').innerHTML = '<p>caf&eacute;</p>';
                            function attach(host, html) {
                                const root = host.attachShadow({mode: 'open'});
                                root.innerHTML = html;
                                return root;
                            }
                            const outer = attach(document.getElementById('outer'), `
                                <style>p { color: red }</style>
                                <p>outer <slot name=used>unused fallback</slot> shadow</p>
                                <p><slot name=unused>fallback</slot></p>
                                <div id=inner></div>`);
                            attach(outer.getElementById('inner'), '<p>inner shadow</p>');
                            attach(document.getElementById('hiddenHost'), '<p>hidden shadow</p>');
                            document.getElementById('closed')
                                .attachShadow({mode: 'closed', serializable: true})
                                .innerHTML = '<p>closed shadow</p>';
                        </script>""";
                case "/download.bin" -> {
                    body = "sample-download-file";
                    exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=heritrix-test.bin");
                }
                case "/iframe" -> body = "<iframe src=framed></iframe>";
                case "/framed" -> body = "<img src=framed.jpg>";
                case "/truncation" -> body = "<img src=large.bin>";
                case "/large.bin" -> {
                    body = "x".repeat(100_000);
                    contentType = "application/octet-stream";
                }
                case "/range.bin" -> {
                    String range = exchange.getRequestHeaders().getFirst("Range");
                    rangeHeaders.add(String.valueOf(range));
                    byte[] bytes = "0123456789".getBytes();
                    int first = 0;
                    int last = bytes.length - 1;
                    if (range != null) {
                        String[] positions = range.substring("bytes=".length()).split("-", -1);
                        first = Integer.parseInt(positions[0]);
                        if (!positions[1].isEmpty()) last = Integer.parseInt(positions[1]);
                        exchange.getResponseHeaders().add("Content-Range",
                                "bytes " + first + "-" + last + "/" + bytes.length);
                    }
                    exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
                    exchange.sendResponseHeaders(range == null ? 200 : 206, last - first + 1);
                    exchange.getResponseBody().write(bytes, first, last - first + 1);
                    exchange.close();
                    return;
                }
                case "/gzip" -> {
                    exchange.getResponseHeaders().add("Content-Encoding", "gzip");
                    exchange.sendResponseHeaders(200, 0);
                    var gzip = new GZIPOutputStream(exchange.getResponseBody());
                    gzip.write("/*hello world*/".getBytes());
                    gzip.close();
                    exchange.close();
                    return;
                }
                default -> status = 404;
            }
            if (exchange.getRequestHeaders().containsKey("Via")) {
                exchange.getResponseHeaders().add("Used-Proxy", "true");
            }
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(status, 0);
            exchange.getResponseBody().write(body.getBytes());
            exchange.close();
        });
        httpServer.start();
        baseUrl = "http://" + httpServer.getAddress().getAddress().getHostAddress() + ":" +
                     httpServer.getAddress().getPort() + "/";
    }

    static void startProcessors() {
        fetcher = new FetchHTTP2(new DefaultServerCache(), null);
        fetcher.setUserAgentProvider(new CrawlMetadata());
        fetcher.start();
        subrequests = new ArrayList<>();
        browserProcessor = newBrowserProcessor("default", List.of("local"));
        browserProcessor.start();
    }

    private static BrowserProcessor newBrowserProcessor(String name, List<?> browsers) {
        var crawlController = new CrawlController();
        crawlController.getScratchDir().setPath(tempDir.resolve(name).toString());
        FetchChain fetchChain = new FetchChain();
        fetchChain.setProcessors(List.of());
        crawlController.setFetchChain(fetchChain);

        DispositionChain dispositionChain = new DispositionChain();
        dispositionChain.setProcessors(List.of(new Processor() {
            @Override
            protected boolean shouldProcess(CrawlURI uri) {
                return true;
            }

            @Override
            protected void innerProcess(CrawlURI uri) {
                subrequests.add(uri);
            }
        }));
        crawlController.setDispositionChain(dispositionChain);
        var processor = new BrowserProcessor(fetcher, crawlController, event -> {}, null);
        processor.setBrowsers(browsers);
        processor.setExecutable(System.getProperty("browserExecutable"));
        return processor;
    }

    @AfterAll
    static void tearDownAll() {
        if (httpServer != null) httpServer.stop(0);
        if (browserProcessor != null) browserProcessor.stop();
        if (fetcher != null) fetcher.stop();
    }

}
