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

package org.archive.crawler.processor;

import com.google.common.io.ByteStreams;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import org.apache.commons.lang3.StringUtils;
import org.archive.crawler.event.CrawlURIDispositionEvent;
import org.archive.crawler.framework.CrawlController;
import org.archive.crawler.framework.Frontier;
import org.archive.crawler.frontier.AbstractFrontier;
import org.archive.io.RecorderLengthExceededException;
import org.archive.io.RecorderTimeoutException;
import org.archive.io.RecordingInputStream;
import org.archive.modules.CrawlURI;
import org.archive.modules.Processor;
import org.archive.modules.ProcessorChain;
import org.archive.modules.behaviors.Behavior;
import org.archive.modules.behaviors.ExtractLinksBehavior;
import org.archive.modules.behaviors.Page;
import org.archive.modules.behaviors.ScrollDownBehavior;
import org.archive.modules.extractor.HTMLLinkContext;
import org.archive.modules.extractor.Hop;
import org.archive.modules.extractor.LinkContext;
import org.archive.modules.extractor.UriErrorLoggerModule;
import org.archive.modules.fetcher.FetchHTTP2;
import org.archive.modules.fetcher.FetchStatusCodes;
import org.archive.modules.index.Capture;
import org.archive.modules.index.CaptureIndex;
import org.archive.modules.index.CapturedResponse;
import org.archive.net.MitmProxy;
import org.archive.net.UURIFactory;
import org.archive.net.webdriver.*;
import org.archive.spring.KeyedProperties;
import org.archive.url.URIException;
import org.archive.util.IdleBarrier;
import org.archive.util.Recorder;
import org.eclipse.jetty.client.ProxyConfiguration;
import org.eclipse.jetty.client.Result;
import org.eclipse.jetty.http.ByteRange;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpHeader;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.lang.System.Logger.Level.ERROR;
import static java.lang.System.Logger.Level.WARNING;
import static org.archive.crawler.event.CrawlURIDispositionEvent.Disposition.FAILED;
import static org.archive.crawler.event.CrawlURIDispositionEvent.Disposition.SUCCEEDED;
import static org.archive.modules.CoreAttributeConstants.A_HTTP_RESPONSE_HEADERS;
import static org.archive.modules.fetcher.FetchErrors.LENGTH_TRUNC;
import static org.archive.modules.fetcher.FetchErrors.TIMER_TRUNC;

/**
 * Opens a web page in a web browser via WebDriver BiDi and runs {@link Behavior}s to interact with the page.
 * Subresources loaded by the browser are recorded using a HTTP proxy. Must be used in conjunction with
 * {@link FetchHTTP2}. Normally defined in the FetchChain after the link extractors.
 */
public class BrowserProcessor extends Processor {
    private static final System.Logger logger = System.getLogger(BrowserProcessor.class.getName());
    protected static final String PAGE_ID_HEADER = "Heritrix-Request-ID";
    protected static final String DESTINATION_HEADER = "Heritrix-Request-Destination";
    private static final String PROXY_PROBE_URL = "https://heritrix-proxy-probe.invalid/";
    private static final long PROXY_PROBE_TIMEOUT_SECONDS = 10;
    private static final EnumSet<HttpHeader> NOT_REPLAYED_HEADERS = EnumSet.of(
            HttpHeader.CONNECTION, HttpHeader.KEEP_ALIVE, HttpHeader.PROXY_CONNECTION,
            HttpHeader.TE, HttpHeader.TRAILER, HttpHeader.TRANSFER_ENCODING, HttpHeader.UPGRADE,
            HttpHeader.CONTENT_LENGTH);
    private static final Map<String,Object> FIREFOX_PREFS = Map.of(
            // send localhost requests via the proxy too (for tests and local crawling)
            "network.proxy.allow_hijacking_localhost", true,
            // disable downloads by setting to something that can't be created as a directory
            "browser.download.dir", "/dev/null",
            "browser.download.folderList", 2,
            // stop scrollbars taking up part of the viewport width
            "ui.useOverlayScrollbars", 1,
            // Firefox 153 ESR on Linux kills tabs' content processes mid-load with site isolation on
            "fission.autostart", false);
    // Firefox doesn't seem to allow setting prefs via capabilities with bidi
    // so drop them in user.js instead
    private static final String USER_JS = FIREFOX_PREFS.entrySet().stream()
            .map(pref -> "user_pref(" + JSONObject.quote(pref.getKey()) + ", "
                    + JSONObject.valueToString(pref.getValue()) + ");\n")
            .collect(Collectors.joining());
    protected final CrawlController crawlController;
    protected MitmProxy proxy;
    protected final FetchHTTP2 fetcher;
    protected final UriErrorLoggerModule uriErrorLoggerModule;
    protected final List<Browser> pool = new CopyOnWriteArrayList<>();
    protected ScheduledExecutorService launcher;
    protected final Object tabsLock = new Object();
    protected final ApplicationEventPublisher eventPublisher;
    protected final Map<String, BrowserPage> pages = new ConcurrentHashMap<>();
    protected final Map<BrowsingContext.Context, String> pageIdsByContext = new ConcurrentHashMap<>();
    protected final Map<String, CompletableFuture<Void>> proxyProbes = new ConcurrentHashMap<>();
    protected final ProcessorChain postFetchChain = new ProcessorChain();
    protected final AtomicLong subresourcesRecorded = new AtomicLong();
    protected final AtomicLong subresourcesReplayed = new AtomicLong();
    protected CaptureIndex captureIndex;
    protected long replayMaxAgeSeconds = 24 * 60 * 60;
    protected List<Behavior> behaviors;
    protected String executable;
    protected List<String> options = List.of("--headless");
    protected int concurrency = 20;
    protected int viewportWidth = 1920;
    protected int viewportHeight = 1080;
    protected List<?> browsers = List.of("local");
    protected int minBrowsers = 1;
    protected int browserIdleTimeoutSeconds = 300;
    protected String proxyBindAddress = "127.0.0.1";
    protected int proxyPort = 0;
    protected List<String> proxyAllowedAddresses = List.of();
    protected String proxyHost = "127.0.0.1";

    public BrowserProcessor(FetchHTTP2 fetcher, CrawlController crawlController, ApplicationEventPublisher eventPublisher,
                            UriErrorLoggerModule uriErrorLoggerModule) {
        this.crawlController = crawlController;
        this.fetcher = fetcher;
        this.eventPublisher = eventPublisher;
        this.uriErrorLoggerModule = uriErrorLoggerModule;
        this.behaviors = List.of(new ScrollDownBehavior(), new ExtractLinksBehavior());
    }

    public synchronized void stop() {
        if (!isRunning) return;
        super.stop();
        if (launcher != null) launcher.shutdownNow();
        if (proxy != null) {
            try {
                proxy.stop();
            } catch (Exception e) {
                logger.log(ERROR, "Error stopping proxy server", e);
            }
        }
        synchronized (tabsLock) {
            tabsLock.notifyAll();
        }
        for (Browser browser : pool) {
            browser.close();
        }
    }

    @Override
    protected boolean shouldProcess(CrawlURI curi) {
        if (curi.getFetchStatus() != 200) return false;
        if (curi.isPrerequisite()) return false;
        String scheme = curi.getUURI().getScheme();
        if (!scheme.equals("https") && !scheme.equals("http")) return false;
        if (!curi.hasContentType("text/html")) return false;
        if (StringUtils.startsWithIgnoreCase(curi.getHttpResponseHeader("Content-Disposition"), "attachment")) {
            return false;
        }
        return true;
    }

    @Override
    public void innerProcess(CrawlURI curi) {
        try {
            for (int attempt = 0; ; attempt++) {
                Browser browser = acquireTabSlot(curi.getClassKey());
                if (browser == null) return; // stopping
                AbstractWebDriverBiDi driver = browser.driver;
                try {
                    visit(curi, driver);
                    return;
                } catch (WebDriverException e) {
                    if (!driver.isAlive()) {
                        logger.log(WARNING, "Browser died while visiting " + curi + ", restarting it", e);
                        browser.restart(driver);
                        if (attempt == 0) continue; // retry once, possibly on another browser
                    } else {
                        logger.log(WARNING, "WebDriver exception visiting " + curi, e);
                    }
                    return;
                } finally {
                    releaseTabSlot(browser);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Waits for a browser with a free tab slot, preferring the one the queue key hashes to so that a site
     * keeps the same browser's cookies and cache.
     *
     * @return the browser, or null if the processor is stopping
     */
    private Browser acquireTabSlot(String queueKey) throws InterruptedException {
        synchronized (tabsLock) {
            while (isRunning) {
                Browser browser = pool.get(Math.floorMod(Objects.hashCode(queueKey), pool.size()));
                if (browser.state == Browser.State.IDLE) browser.wake();
                if (browser.state != Browser.State.WAKING && !browser.hasFreeTabSlot()) {
                    browser = pool.stream().filter(Browser::hasFreeTabSlot)
                            .min(Comparator.comparingInt(b -> b.openTabs)).orElse(null);
                    if (browser == null) {
                        pool.stream().filter(b -> b.state == Browser.State.IDLE).findFirst().ifPresent(Browser::wake);
                    }
                }
                if (browser != null && browser.hasFreeTabSlot()) {
                    browser.openTabs++;
                    browser.pagesVisited++;
                    return browser;
                }
                tabsLock.wait();
            }
            return null;
        }
    }

    private void releaseTabSlot(Browser browser) {
        synchronized (tabsLock) {
            browser.openTabs--;
            if (browser.openTabs == 0) browser.idleSince = System.nanoTime();
            tabsLock.notifyAll();
        }
    }

    @Override
    protected JSONObject toCheckpointJson() throws JSONException {
        return super.toCheckpointJson()
                .put("subresourcesRecorded", subresourcesRecorded.get())
                .put("subresourcesReplayed", subresourcesReplayed.get());
    }

    @Override
    protected void fromCheckpointJson(JSONObject json) throws JSONException {
        super.fromCheckpointJson(json);
        subresourcesRecorded.set(json.getLong("subresourcesRecorded"));
        subresourcesReplayed.set(json.optLong("subresourcesReplayed"));
    }

    @Override
    public String report() {
        StringBuilder builder = new StringBuilder();
        builder.append(super.report());
        builder.append("  Pages visited: ").append(getURICount()).append("\n");
        builder.append("  Subresources recorded: ").append(subresourcesRecorded.get()).append("\n");
        builder.append("  Subresources replayed: ").append(subresourcesReplayed.get()).append("\n");
        synchronized (tabsLock) {
            for (Browser browser : pool) {
                builder.append("  Browser ").append(browser.id).append(": ")
                        .append(browser.state.name().toLowerCase()).append(", ")
                        .append(browser.openTabs).append(" open tabs, ")
                        .append(browser.pagesVisited).append(" pages visited, ")
                        .append(browser.restarts).append(" restarts");
                if (browser.lastFailure != null) {
                    builder.append(", last failure: ").append(browser.lastFailure);
                }
                builder.append("\n");
            }
        }
        for (var behavior : behaviors) {
            builder.append(behavior.report());
        }
        return builder.toString();
    }

    private void visit(CrawlURI curi, WebDriverBiDi driver) throws InterruptedException {
        String pageId = UUID.randomUUID().toString();
        var tab = driver.browsingContext().create(BrowsingContext.CreateType.tab).context();
        Set<String> unrecordedSubresources = ConcurrentHashMap.newKeySet();
        try {
            String userAgent = curi.getUserAgent();
            if (userAgent == null) userAgent = fetcher.getUserAgentProvider().getUserAgent();
            BrowserPage page = new BrowserPage(curi, new IdleBarrier(), driver, tab, fetcher.getProxy(), userAgent,
                    new CompletableFuture<>(), uriErrorLoggerModule, unrecordedSubresources);
            pages.put(pageId, page);
            pageIdsByContext.put(tab, pageId);
            interceptRequests(driver, tab);
            driver.browsingContext().setViewport(tab,
                    new BrowsingContext.Viewport(viewportWidth, viewportHeight), 1.0);
            curi.getAttachedResources().clear();
            BrowsingContext.NavigateResult navigation;

            try {
                navigation = driver.browsingContext().navigate(tab, curi.getURI(), BrowsingContext.ReadinessState.complete);
            } catch (WebDriverException e) {
                if ("net::ERR_ABORTED".equals(e.getMessage())) return; // Chrome: probably download started
                throw e;
            }
            if (navigation.url().equals("about:blank")) {
                try {
                    page.downloadStarted().get(1, TimeUnit.SECONDS);
                    return; // Firefox: download started
                } catch (ExecutionException | TimeoutException e) {
                    throw new WebDriverException("Navigation ended at about:blank, the tab may have crashed");
                }
            }

            logger.log(System.Logger.Level.DEBUG, "Navigated to {0}", navigation);

            // Wait for network activity to stop
            if (!page.networkActivity().awaitIdleFor(Duration.ofMillis(500), Duration.ofSeconds(30))) {
                logger.log(System.Logger.Level.DEBUG, "Timed out waiting network activity to stop on {0}", curi);
            }

            for (Behavior behavior : behaviors) {
                if (!behavior.getEnabled()) continue;
                try {
                    behavior.run(page);
                } catch (WebDriverException e) {
                    if (!driver.isAlive()) throw e; // browser died: restart it and revisit the page
                    logger.log(ERROR, "Error running " + behavior.getClass().getName() + " on " + curi, e);
                } catch (Exception e) {
                    logger.log(ERROR, "Error running " + behavior.getClass().getName() + " on " + curi, e);
                }
            }

            // Wait for requests the behaviors triggered, such as lazy-loaded images
            if (!behaviors.isEmpty() && !page.awaitNetworkIdle()) {
                logger.log(System.Logger.Level.DEBUG,
                        "Timed out waiting network activity to stop after behaviors on {0}", curi);
            }

            curi.getAnnotations().add("browser");
        } finally {
            pageIdsByContext.values().removeIf(pageId::equals);
            pages.remove(pageId);
            try {
                driver.browsingContext().close(tab);
            } catch (WebDriverException e) {
                logger.log(WARNING, "Error closing tab for " + curi, e);
            }
            for (String url : unrecordedSubresources) {
                try {
                    curi.getOutLinks().add(
                            curi.createCrawlURI(url, LinkContext.EMBED_MISC, Hop.EMBED));
                } catch (URIException e) {
                    if (uriErrorLoggerModule != null) {
                        uriErrorLoggerModule.logUriError(e, curi.getUURI(), url);
                    }
                }
            }
        }
    }

    public void start() {
        if (isRunning) return;
        if (browsers.isEmpty()) throw new IllegalArgumentException("browsers must not be empty");
        List<BrowserConfig> configs = browsers.stream().map(BrowserProcessor::toConfig).toList();
        if (minBrowsers > browsers.size()) {
            throw new IllegalArgumentException("minBrowsers is " + minBrowsers + " but only " + browsers.size()
                    + " browsers are configured");
        }
        super.start();

        // subresources go through the rest of the fetch chain as if fetched by the fetcher
        List<Processor> processors = crawlController.getFetchChain().getProcessors();
        int fetcherIndex = processors.indexOf(fetcher);
        if (fetcherIndex < 0) {
            logger.log(WARNING, "The fetcher isn't in the fetch chain, so subresources recorded "
                    + "by the browser won't be processed further");
            postFetchChain.setProcessors(List.of());
        } else {
            postFetchChain.setProcessors(processors.subList(fetcherIndex + 1, processors.size())
                    .stream().filter(processor -> !(processor instanceof BrowserProcessor))
                    .toList());
        }
        Path scratchDir = crawlController.getScratchDir().getFile().toPath();
        try {
            // if this is the first launch, scratchDir may not exist yet
            Files.createDirectories(scratchDir);
        } catch (IOException e) {
            logger.log(ERROR, "Error creating scratch directory", e);
            throw new UncheckedIOException(e);
        }
        if (proxy == null) {
            proxy = new MitmProxy(this::handleProxyRequest, scratchDir.resolve("proxy.keystore").toString(),
                    proxyBindAddress, proxyPort, proxyAllowedAddresses);
        }
        try {
            proxy.start();
        } catch (Exception e) {
            logger.log(ERROR, "Error starting proxy server", e);
            throw new RuntimeException(e);
        }
        launcher = Executors.newScheduledThreadPool(browsers.size(), new ThreadFactoryBuilder()
                .setNameFormat("BrowserProcessor-launcher-%d").setDaemon(true).build());
        pool.clear();
        for (int i = 0; i < browsers.size(); i++) {
            pool.add(new Browser(i, configs.get(i)));
        }
        CompletableFuture.allOf(pool.stream()
                .map(browser -> CompletableFuture.runAsync(browser::launch, launcher))
                .toArray(CompletableFuture[]::new)).join();
        long up = pool.stream().filter(browser -> browser.state == Browser.State.UP).count();
        if (up < minBrowsers) {
            stop();
            throw new IllegalStateException("Only " + up + " of " + pool.size() + " browsers started but minBrowsers is "
                    + minBrowsers + ", see the log for the errors");
        }
        if (browserIdleTimeoutSeconds > 0) {
            long checkSeconds = Math.min(browserIdleTimeoutSeconds, 60);
            launcher.scheduleWithFixedDelay(() -> pool.forEach(Browser::closeIfIdle),
                    checkSeconds, checkSeconds, TimeUnit.SECONDS);
        }
    }

    private static BrowserConfig toConfig(Object browser) {
        BrowserConfig config = browser instanceof String string ? BrowserConfig.parse(string) : (BrowserConfig) browser;
        if (config instanceof SshBrowser ssh && ssh.uri() == null) {
            throw new IllegalArgumentException("SshBrowser uri must be set");
        }
        if (config instanceof GridBrowser grid && grid.uri() == null) {
            throw new IllegalArgumentException("GridBrowser uri must be set");
        }
        return config;
    }

    private static void interceptRequests(WebDriverBiDi driver, BrowsingContext.Context tab) {
        driver.network().addIntercept(List.of(Network.InterceptPhase.beforeRequestSent), List.of(tab),
                List.of(new Network.UrlPatternPattern("pattern", "http"),
                        new Network.UrlPatternPattern("pattern", "https")));
    }

    private void handleContextCreated(BrowsingContext.ContextCreated event) {
        // frames belong to the page of the context they were created in
        String pageId = event.parent() == null ? null : pageIdsByContext.get(event.parent());
        if (pageId != null) pageIdsByContext.put(event.context(), pageId);
    }

    private void handleDownloadWillBegin(BrowsingContext.DownloadWillBegin event) {
        String pageId = pageIdsByContext.get(event.context());
        BrowserPage page = pageId == null ? null : pages.get(pageId);
        if (page != null) page.downloadStarted().complete(null);
    }

    private void handleBeforeRequestSent(WebDriverBiDi driver, Network.BeforeRequestSent event) {
        if (event.request().url().startsWith("data:") || !event.isBlocked()) return;
        List<Network.Header> requestHeaders = event.request().headers();
        String pageId = pageIdsByContext.get(event.context());
        if (pageId != null) {
            requestHeaders.add(new Network.Header(PAGE_ID_HEADER, pageId));
            String destination = event.request().destination();
            if (destination != null && !destination.isEmpty()) {
                requestHeaders.add(new Network.Header(DESTINATION_HEADER, destination));
            }
            BrowserPage page = pages.get(pageId);
            if (page != null) {
                String userAgent = page.userAgent();
                if (userAgent != null) {
                    requestHeaders.removeIf(header -> header.name().equalsIgnoreCase("User-Agent"));
                    requestHeaders.add(new Network.Header("User-Agent", userAgent));
                }
            }
        }
        driver.network().continueRequestAsync(event.request().request(), requestHeaders)
                .exceptionally(e -> {
                    logger.log(WARNING, "Error continuing request " + event.request().url() + ": " + e);
                    return null;
                });
    }

    private void handleProxyRequest(MitmProxy.Request proxyRequest) throws IOException {
        logger.log(System.Logger.Level.DEBUG, "Handling proxy request {0}", proxyRequest);
        String pageId = proxyRequest.request().getHeaders().get(PAGE_ID_HEADER);
        CompletableFuture<Void> probe = pageId == null ? null : proxyProbes.get(pageId);
        if (probe != null) {
            proxyRequest.sendResponse(200, Map.of("Content-Type", "text/plain"), new ByteArrayInputStream(new byte[0]));
            probe.complete(null);
            return;
        }
        BrowserPage page = pageId == null ? null : pages.get(pageId);
        if (page == null) {
            String message = "Missing or invalid " + PAGE_ID_HEADER + " header\n";
            proxyRequest.sendResponse(403, Map.of("Content-Type", "text/plain"),
                    new ByteArrayInputStream(message.getBytes(StandardCharsets.UTF_8)));
            return;
        }
        CrawlURI curi = page.curi();

        // FIXME: more accurate to annotate with another header indicating this is the main request?
        if (proxyRequest.request().getMethod().equals("GET") && curi.getURI().equals(proxyRequest.url())) {
            // Replay page response
            // FIXME: this probably doesn't handle duplicate headers (e.g. Set-Cookie) properly
            var headers = (Map<String,String>)curi.getData().get(A_HTTP_RESPONSE_HEADERS);
            proxyRequest.sendResponse(curi.getFetchStatus(), headers, curi.getRecorder().getContentReplayInputStream());
        } else {
            ByteRange range = requestedRange(proxyRequest, Long.MAX_VALUE);
            if (replay(page, proxyRequest, range != null)) return;
            if (range != null && range.first() != 0) {
                // fetching the whole resource could delay the browser, so leave it to the frontier
                page.unrecordedSubresources().add(proxyRequest.url());
                proxyRequest.setListener(new UnrecordedExchange());
            } else {
                // Record the whole exchange as a subresource
                if (range != null) {
                    // the browser may stop reading its range before the recording finishes
                    page.unrecordedSubresources().add(proxyRequest.url());
                    proxyRequest.serveRequestedRange();
                }
                proxyRequest.setListener(new SubresourceRecorder(page, proxyRequest.url(),
                        proxyRequest.request().getHeaders().get(DESTINATION_HEADER)));
            }
            proxyRequest.setUpstreamProxy(page.proxy);
        }
    }

    /**
     * The single range a GET request asks for in a resource of the given length.
     *
     * @return the range, or null if there isn't one or it's unsatisfiable
     */
    private static ByteRange requestedRange(MitmProxy.Request proxyRequest, long length) {
        if (!proxyRequest.request().getMethod().equals("GET")) return null;
        List<ByteRange> ranges = ByteRange.parse(
                proxyRequest.request().getHeaders().getValuesList(HttpHeader.RANGE), length);
        return ranges.size() == 1 ? ranges.get(0) : null;
    }

    /**
     * Responds with a recent capture of the requested subresource, if there is one, or the
     * requested range of it.
     *
     * @param ranged whether the request asks for a single range
     * @return false if the subresource needs to be fetched
     */
    private boolean replay(BrowserPage page, MitmProxy.Request proxyRequest, boolean ranged)
            throws IOException {
        if (captureIndex == null || replayMaxAgeSeconds <= 0
                || !proxyRequest.request().getMethod().equals("GET")) {
            return false;
        }
        CrawlURI curi = page.curi().createCrawlURI(proxyRequest.url(), LinkContext.EMBED_MISC,
                Hop.EMBED);
        String canonical = canonicalize(curi.getURI());
        Capture capture = captureIndex.latest(canonical);
        if (capture == null || capture.truncated()
                || capture.time() < System.currentTimeMillis() - replayMaxAgeSeconds * 1000) {
            return false;
        }
        CapturedResponse response;
        try {
            response = CapturedResponse.open(capture);
        } catch (IOException e) {
            logger.log(WARNING, "Error reading capture of " + curi + ", fetching it instead", e);
            return false;
        }
        try (response) {
            HttpFields.Mutable headers = HttpFields.build();
            response.headers().forEach(h -> headers.add(h.getName(), h.getValue()));
            String location = headers.get(HttpHeader.LOCATION);
            if (location != null && isRedirectTo(curi, canonical, location)) return false;
            headers.remove(NOT_REPLAYED_HEADERS);
            long length = response.bodyLength();
            String ifRange = proxyRequest.request().getHeaders().get(HttpHeader.IF_RANGE);
            if (ranged && response.status() == 200 && length >= 0
                    && !headers.contains(HttpHeader.CONTENT_ENCODING)
                    && MitmProxy.ifRangeMatches(ifRange, headers.get(HttpHeader.ETAG),
                            headers.get(HttpHeader.LAST_MODIFIED))) {
                sendRange(proxyRequest, headers, response.body(), length,
                        requestedRange(proxyRequest, length));
            } else {
                proxyRequest.sendResponse(response.status(), headers, response.body());
            }
        }
        subresourcesReplayed.incrementAndGet();
        return true;
    }

    /**
     * Sends a range of a body as a 206 Partial Content, or a 416 Range Not Satisfiable if the
     * range is null.
     */
    private static void sendRange(MitmProxy.Request proxyRequest, HttpFields.Mutable headers,
                                  InputStream body, long length, ByteRange range)
            throws IOException {
        if (range == null) {
            String contentRange = ByteRange.toNonSatisfiableHeaderValue(length);
            proxyRequest.sendResponse(416, HttpFields.build()
                    .put(HttpHeader.CONTENT_RANGE, contentRange), InputStream.nullInputStream());
            return;
        }
        body.skipNBytes(range.first());
        headers.put(HttpHeader.CONTENT_RANGE, range.toHeaderValue(length))
                .put(HttpHeader.CONTENT_LENGTH, range.getLength());
        proxyRequest.sendResponse(206, headers, ByteStreams.limit(body, range.getLength()));
    }

    /**
     * Whether a redirect leads back to a URL the frontier considers the same, such as
     * www.example.com to example.com. Replaying one would send the browser round in a loop.
     */
    private boolean isRedirectTo(CrawlURI curi, String canonical, String location) {
        try {
            String target = UURIFactory.getInstance(curi.getUURI(), location).toString();
            return canonicalize(target).equals(canonical);
        } catch (URIException e) {
            return false;
        }
    }

    /**
     * Canonicalizes a URL with the frontier's canonicalization policy.
     */
    private String canonicalize(String uri) {
        if (!(crawlController.getFrontier() instanceof AbstractFrontier frontier)) return uri;
        return frontier.getFrontierPreparer().getCanonicalizationPolicy().canonicalize(uri);
    }

    /**
     * A list of {@link Behavior}s to run on each page.
     */
    public void setBehaviors(List<Behavior> behaviors) {
        this.behaviors = behaviors;
    }

    public List<Behavior> getBehaviors() {
        return behaviors;
    }

    /**
     * Webdriver executable to launch. If null, will try several common paths, or on a remote machine firefox and
     * then chromedriver on the PATH.
     * <p>
     * Firefox can be used directly as it implements WebDriver BiDI natively. To use Chrome set this to a
     * <a href="https://developer.chrome.com/docs/chromedriver">ChromeDriver</a> executable.
     */
    public void setExecutable(String executable) {
        this.executable = executable;
    }

    public String getExecutable() {
        return executable;
    }

    public List<String> getOptions() {
        return options;
    }

    /**
     * Extra command-line options to be passed to the webdriver executable.
     */
    public void setOptions(List<String> options) {
        this.options = options;
    }

    public int getConcurrency() {
        return concurrency;
    }

    /**
     * Maximum number of web pages that can be open in each browser at once.
     */
    public void setConcurrency(int concurrency) {
        this.concurrency = concurrency;
    }

    public int getViewportWidth() {
        return viewportWidth;
    }

    /**
     * Width in pixels of the browser window.
     */
    public void setViewportWidth(int viewportWidth) {
        this.viewportWidth = viewportWidth;
    }

    public int getViewportHeight() {
        return viewportHeight;
    }

    /**
     * Height in pixels of the browser window.
     */
    public void setViewportHeight(int viewportHeight) {
        this.viewportHeight = viewportHeight;
    }

    public int getMinBrowsers() {
        return minBrowsers;
    }

    /**
     * Minimum number of browsers that must launch for the processor to start. Browsers that fail to launch, or
     * crash and fail to relaunch, are retried in the background with an increasing delay.
     */
    public void setMinBrowsers(int minBrowsers) {
        this.minBrowsers = minBrowsers;
    }

    public int getBrowserIdleTimeoutSeconds() {
        return browserIdleTimeoutSeconds;
    }

    /**
     * Closes a browser that has had no open pages for at least this many seconds, and launches it again when a
     * page needs it. Zero keeps browsers open until the processor stops.
     */
    public void setBrowserIdleTimeoutSeconds(int browserIdleTimeoutSeconds) {
        this.browserIdleTimeoutSeconds = browserIdleTimeoutSeconds;
    }

    public CaptureIndex getCaptureIndex() {
        return captureIndex;
    }

    /**
     * Index of captures written to WARC files. When set, a GET subresource that was captured within
     * {@link #setReplayMaxAgeSeconds(long) replayMaxAgeSeconds} is served to the browser from the
     * WARC file instead of being fetched again. Replayed subresources aren't logged or written
     * again. Autowired if the job has one, which the WARC writer also adds to.
     */
    @Autowired(required = false)
    public void setCaptureIndex(CaptureIndex captureIndex) {
        this.captureIndex = captureIndex;
    }

    public long getReplayMaxAgeSeconds() {
        return replayMaxAgeSeconds;
    }

    /**
     * Oldest capture to replay, in seconds. 0 disables replay.
     */
    public void setReplayMaxAgeSeconds(long replayMaxAgeSeconds) {
        this.replayMaxAgeSeconds = replayMaxAgeSeconds;
    }

    public List<?> getBrowsers() {
        return browsers;
    }

    /**
     * Browsers to open pages in, one per entry. Pages from the same queue are opened in the same browser while it
     * has a free tab, so that a site keeps one browser's cookies and cache.
     * <p>
     * Each entry is a string or a {@link LocalBrowser}, {@link SshBrowser} or {@link GridBrowser} bean. A bean can
     * override {@code concurrency}, {@code executable} and {@code options} for that browser. The strings are shorthand
     * for a bean with nothing overridden:
     * <ul>
     * <li>{@code local} launches {@link #setExecutable(String) executable} on this machine.</li>
     * <li>{@code ssh://[user@]host[:port]} launches it on another machine using the ssh command, which carries the
     * WebDriver BiDi connection and the browser's requests to the recording proxy. The remote machine needs sshd, a
     * POSIX login shell and the browser on the PATH of a non-interactive login (or {@code executable} set). Login must
     * work without a prompt, for example with a key in ssh-agent, and the host key must already be known. Settings in
     * ~/.ssh/config apply. The browser gets a fresh profile directory under ~/.cache/heritrix-browser on the remote
     * machine, removed when it exits. The remote machine can't be this one, as the WebDriver BiDi port is forwarded to
     * the same port number here.</li>
     * <li>{@code http://host:port} opens a session on a WebDriver server such as a Selenium Grid, as described under
     * {@link GridBrowser}.</li>
     * </ul>
     */
    public void setBrowsers(List<?> browsers) {
        this.browsers = browsers;
    }

    public String getProxyBindAddress() {
        return proxyBindAddress;
    }

    /**
     * Address the recording proxy listens on. Browsers on other machines that connect to the proxy directly, rather
     * than through ssh, need it to listen on an address they can reach, such as 0.0.0.0 for all. It also listens on
     * loopback for the other browsers.
     */
    public void setProxyBindAddress(String proxyBindAddress) {
        this.proxyBindAddress = proxyBindAddress;
    }

    public int getProxyPort() {
        return proxyPort;
    }

    /**
     * Port the recording proxy listens on, or 0 for any free port.
     */
    public void setProxyPort(int proxyPort) {
        this.proxyPort = proxyPort;
    }

    public String getProxyHost() {
        return proxyHost;
    }

    /**
     * Host name or address that Grid browsers use to reach the recording proxy, typically this machine's address
     * on the Grid's network.
     */
    public void setProxyHost(String proxyHost) {
        this.proxyHost = proxyHost;
    }

    public List<String> getProxyAllowedAddresses() {
        return proxyAllowedAddresses;
    }

    /**
     * Machines allowed to use the recording proxy besides this one, as IP addresses ({@code 192.168.1.20}), CIDR
     * ranges ({@code 192.168.1.0/24}) or address ranges ({@code 192.168.1.20-192.168.1.29}). Requests from anywhere
     * else are refused.
     */
    public void setProxyAllowedAddresses(List<String> proxyAllowedAddresses) {
        this.proxyAllowedAddresses = proxyAllowedAddresses;
    }

    /**
     * The link context of a subresource, going by what the browser loaded it for. Documents loaded
     * into frames get the element as their context, so they can be told apart from other embeds.
     */
    static LinkContext linkContext(String destination) {
        if (destination == null) return LinkContext.EMBED_MISC;
        return switch (destination) {
            case "frame", "iframe", "object", "embed" -> HTMLLinkContext.get(destination);
            default -> LinkContext.EMBED_MISC;
        };
    }

    /**
     * Records the request and response for a subresource the browser loads via the MITM proxy.
     */
    private class SubresourceRecorder implements MitmProxy.ExchangeListener {
        private final CrawlURI curi;
        private final WritableByteChannel requestRecorder;
        private final WritableByteChannel responseRecorder;
        private final BrowserPage page;
        private final String url;
        private String method;
        private boolean recordingFailed;
        private boolean truncated;

        public SubresourceRecorder(BrowserPage page, String url, String destination)
                throws IOException {
            this.page = page;
            this.url = url;
            this.curi = page.curi().createCrawlURI(url, linkContext(destination), Hop.EMBED);
            String requestId = UUID.randomUUID().toString();
            Recorder recorder = new Recorder(crawlController.getScratchDir().getFile(),
                    getClass().getSimpleName() + "-" + requestId,
                    crawlController.getRecorderOutBufferBytes(),
                    crawlController.getRecorderInBufferBytes());
            this.curi.setRecorder(recorder);
            fetcher.beginRecording(curi, recorder);
            this.curi.getAnnotations().add("subresource");
            this.requestRecorder = Channels.newChannel(recorder.outputWrap(null));
            //noinspection resource
            this.responseRecorder = Channels.newChannel(((RecordingInputStream)recorder.inputWrap(null)).asOutputStream());
            this.page.networkActivity().begin();
        }

        @Override
        public void onBegin(org.eclipse.jetty.client.Request request) {
            request.headers(headers -> headers.remove(PAGE_ID_HEADER).remove(DESTINATION_HEADER)
                    .remove(HttpHeader.RANGE)
                    .remove(HttpHeader.IF_RANGE));
        }

        @Override
        public void onHeaders(org.eclipse.jetty.client.Request request) {
            try {
                this.method = request.getMethod();
                FetchHTTP2.recordRequest(request, curi.getRecorder());
            } catch (Exception e) {
                logger.log(ERROR, "Error recording request header of {0}", curi, e);
                recordingFailed = true;
            }
        }

        @Override
        public void onContent(org.eclipse.jetty.client.Request request, ByteBuffer content) {
            try {
                requestRecorder.write(content.duplicate());
            } catch (Exception e) {
                logger.log(ERROR, "Error recording request body of {0}", curi, e);
                recordingFailed = true;
            }
        }

        @Override
        public void onHeaders(org.eclipse.jetty.client.Response response) {
            try {
                String header = FetchHTTP2.formatResponseHeader(response);
                responseRecorder.write(ByteBuffer.wrap(header.getBytes(StandardCharsets.ISO_8859_1)));
            } catch (Exception e) {
                logger.log(ERROR, "Error recording response header of " + curi, e);
                recordingFailed = true;
            }
            fetcher.updateCrawlURIWithResponseHeader(curi, response);
        }

        @Override
        public void onContent(org.eclipse.jetty.client.Response response, ByteBuffer content) {
            if (truncated) return; // already hit a limit; stop recording but treat as success
            try {
                responseRecorder.write(content.duplicate());
            } catch (RecorderLengthExceededException e) {
                curi.getAnnotations().add(LENGTH_TRUNC);
                truncated = true;
            } catch (RecorderTimeoutException e) {
                curi.getAnnotations().add(TIMER_TRUNC);
                truncated = true;
            } catch (Exception e) {
                logger.log(ERROR, "Error recording response body of " + curi, e);
                recordingFailed = true;
            }
        }

        @Override
        public void onComplete(Result result) {
            try {
                curi.getRecorder().close();
                fetcher.updateCrawlURIOnCompletion(curi, curi.getRecorder());

                if (recordingFailed) {
                    curi.setFetchStatus(FetchStatusCodes.S_RUNTIME_EXCEPTION);
                } else if (result.isFailed() && !truncated) {
                    Throwable failure = result.getFailure();
                    if (failure != null) curi.getNonFatalFailures().add(failure);
                    curi.setFetchStatus(failure instanceof TimeoutException
                            ? FetchStatusCodes.S_TIMEOUT : FetchStatusCodes.S_CONNECT_FAILED);
                } else {
                    subresourcesRecorded.incrementAndGet();
                    curi.getOverlayNames(); // for sideeffect of creating the overlayNames list

                    Frontier frontier = crawlController.getFrontier();
                    if ("GET".equals(method)) {
                        curi.setCanonicalString(canonicalize(curi.getURI()));
                        if (frontier != null) frontier.considerIncluded(curi);
                    }

                    KeyedProperties.loadOverridesFrom(curi);
                    try {
                        postFetchChain.process(curi, null);

                        if (frontier != null) frontier.beginDisposition(curi);
                        try {
                            crawlController.getDispositionChain().process(curi, null);
                        } finally {
                            if (frontier != null) frontier.endDisposition();
                        }
                    } finally {
                        KeyedProperties.clearOverridesFrom(curi);
                    }
                }

                if (curi.isSuccess()) {
                    page.unrecordedSubresources().remove(url);
                    eventPublisher.publishEvent(new CrawlURIDispositionEvent(this, curi, SUCCEEDED));
                } else {
                    eventPublisher.publishEvent(new CrawlURIDispositionEvent(this, curi, FAILED));
                }

                if (crawlController.getLoggerModule() != null) {
                    curi.aboutToLog();
                    crawlController.getLoggerModule().getUriProcessing().log(java.util.logging.Level.INFO,
                            curi.getUURI().toString(), curi);
                }
            } catch (Exception e) {
                logger.log(ERROR, "Error completing " + curi, e);
            } finally {
                page.networkActivity().end();
                curi.getRecorder().cleanup();
            }
        }
    }

    /**
     * Forwards an exchange without recording it.
     */
    private static class UnrecordedExchange implements MitmProxy.ExchangeListener {
        @Override
        public void onBegin(org.eclipse.jetty.client.Request request) {
            request.headers(headers -> headers.remove(PAGE_ID_HEADER).remove(DESTINATION_HEADER));
        }

        @Override
        public void onHeaders(org.eclipse.jetty.client.Request request) {
        }

        @Override
        public void onContent(org.eclipse.jetty.client.Request request, ByteBuffer content) {
        }

        @Override
        public void onHeaders(org.eclipse.jetty.client.Response response) {
        }

        @Override
        public void onContent(org.eclipse.jetty.client.Response response, ByteBuffer content) {
        }

        @Override
        public void onComplete(Result result) {
        }
    }

    /**
     * Launches a browser and restarts it if it dies. Tracks how many of its
     * {@link #setConcurrency tab slots} are in use.
     */
    protected class Browser {
        private static final long INITIAL_RETRY_DELAY_SECONDS = 30;
        private static final long MAX_RETRY_DELAY_SECONDS = 600;
        protected enum State { UP, IDLE, WAKING, DOWN }
        protected final int id;
        private final BrowserConfig config;
        protected volatile AbstractWebDriverBiDi driver;
        protected volatile State state = State.DOWN;
        protected volatile String lastFailure;
        protected volatile int restarts;
        protected int openTabs; // guarded by tabsLock
        protected long pagesVisited; // guarded by tabsLock
        private volatile long idleSince;
        private long retryDelaySeconds = INITIAL_RETRY_DELAY_SECONDS; // guarded by this

        Browser(int id, BrowserConfig config) {
            this.id = id;
            this.config = config;
        }

        int concurrency() {
            return config.getConcurrency() != null ? config.getConcurrency() : concurrency;
        }

        private String executable() {
            return config.getExecutable() != null ? config.getExecutable() : executable;
        }

        private List<String> options() {
            return config.getOptions() != null ? config.getOptions() : options;
        }

        private boolean hasFreeTabSlot() {
            return state == State.UP && openTabs < concurrency();
        }

        /**
         * Launches the browser, or if that fails schedules another attempt after a delay.
         */
        void launch() {
            AbstractWebDriverBiDi newDriver;
            try {
                newDriver = createWebDriver();
            } catch (Exception e) {
                synchronized (this) {
                    if (!isRunning) return;
                    state = State.DOWN;
                    lastFailure = e.toString();
                    logger.log(ERROR, "Failed to launch browser " + id + ", retrying in " + retryDelaySeconds + "s", e);
                    schedule(this::launch, retryDelaySeconds);
                    retryDelaySeconds = Math.min(retryDelaySeconds * 2, MAX_RETRY_DELAY_SECONDS);
                }
                synchronized (tabsLock) {
                    tabsLock.notifyAll();
                }
                return;
            }
            synchronized (this) {
                if (!isRunning) {
                    closeQuietly(newDriver);
                    return;
                }
                driver = newDriver;
                idleSince = System.nanoTime();
                state = State.UP;
                lastFailure = null;
                retryDelaySeconds = INITIAL_RETRY_DELAY_SECONDS;
            }
            synchronized (tabsLock) {
                tabsLock.notifyAll();
            }
        }

        /**
         * Marks the browser down and launches a replacement, unless another thread already has.
         */
        void restart(AbstractWebDriverBiDi deadDriver) {
            synchronized (this) {
                if (driver != deadDriver || state != State.UP) return;
                state = State.DOWN;
                restarts++;
            }
            schedule(() -> {
                closeQuietly(deadDriver);
                launch();
            }, 0);
        }

        /**
         * Launches the browser again after it was closed for being idle.
         */
        synchronized void wake() {
            if (state != State.IDLE) return;
            state = State.WAKING;
            schedule(this::launch, 0);
        }

        void closeIfIdle() {
            AbstractWebDriverBiDi idleDriver;
            synchronized (tabsLock) {
                synchronized (this) {
                    if (state != State.UP || openTabs > 0 || System.nanoTime() - idleSince
                            < TimeUnit.SECONDS.toNanos(browserIdleTimeoutSeconds)) return;
                    state = State.IDLE;
                    idleDriver = driver;
                }
            }
            closeQuietly(idleDriver);
        }

        synchronized void close() {
            state = State.DOWN;
            if (driver != null) closeQuietly(driver);
        }

        private AbstractWebDriverBiDi createWebDriver() throws Exception {
            AbstractWebDriverBiDi driver = config instanceof GridBrowser grid
                    ? new RemoteWebDriverBiDi(grid.uri(), grid.getUsername(), grid.getPassword(), gridCapabilities())
                    : launchWebDriver();
            try {
                driver.session().subscribe(List.of("browsingContext.contextCreated",
                        "browsingContext.downloadWillBegin", "network.beforeRequestSent"), null);
                driver.on(BrowsingContext.ContextCreated.class, event -> handleContextCreated(event));
                driver.on(Network.BeforeRequestSent.class, event -> handleBeforeRequestSent(driver, event));
                driver.on(BrowsingContext.DownloadWillBegin.class, event -> handleDownloadWillBegin(event));
                probeProxy(driver);
            } catch (Exception e) {
                driver.close();
                throw e;
            }
            return driver;
        }

        private String gridProxyAddress() {
            return (proxyHost.contains(":") ? "[" + proxyHost + "]" : proxyHost) + ":" + proxy.getPort();
        }

        /**
         * Checks that the browser can reach the recording proxy by loading a page through it with a page ID, as
         * {@link #visit} does. The proxy answers the page itself.
         */
        private void probeProxy(AbstractWebDriverBiDi driver) throws Exception {
            String probeId = UUID.randomUUID().toString();
            var reached = new CompletableFuture<Void>();
            proxyProbes.put(probeId, reached);
            var tab = driver.browsingContext().create(BrowsingContext.CreateType.tab).context();
            try {
                pageIdsByContext.put(tab, probeId);
                interceptRequests(driver, tab);
                driver.browsingContext().navigate(tab, PROXY_PROBE_URL, BrowsingContext.ReadinessState.none);
                reached.get(PROXY_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException | WebDriverException e) {
                String proxyAddress = config instanceof GridBrowser ? gridProxyAddress() : "127.0.0.1:" + proxy.getPort();
                String message = "Browser " + id + " did not reach the recording proxy at " + proxyAddress;
                if (config instanceof SshBrowser) {
                    message += " through ssh";
                }
                if (e instanceof TimeoutException) {
                    message += " within " + PROXY_PROBE_TIMEOUT_SECONDS + " seconds";
                } else {
                    message += ": " + e.getMessage();
                }
                if (config instanceof GridBrowser) {
                    message += ". Check proxyBindAddress, proxyHost and proxyAllowedAddresses.";
                }
                throw new IOException(message, e);
            } finally {
                proxyProbes.remove(probeId);
                pageIdsByContext.remove(tab);
                try {
                    driver.browsingContext().close(tab);
                } catch (WebDriverException e) {
                    logger.log(WARNING, "Error closing the proxy probe tab of browser " + id, e);
                }
            }
        }

        private Session.CapabilitiesRequest gridCapabilities() {
            String proxyAddress = gridProxyAddress();
            Map<String,Object> alwaysMatch = Map.of("acceptInsecureCerts", true,
                    "proxy", new Session.ProxyConfiguration("manual", proxyAddress, proxyAddress));
            var chromeArgs = new ArrayList<>(options());
            chromeArgs.add("proxy-bypass-list=<-loopback>");
            chromeArgs.add("hide-scrollbars");
            String browserName = ((GridBrowser) config).getBrowserName();
            // no catch-all, as Grid may prefer it over the others
            var firstMatch = new ArrayList<Map<String,Object>>();
            if (browserName == null || browserName.equals("chrome")) {
                firstMatch.add(Map.of("browserName", "chrome",
                        "goog:chromeOptions", Map.of(
                                "args", chromeArgs,
                                "prefs", Map.of("download_restrictions", 3))));
            }
            if ("MicrosoftEdge".equals(browserName)) {
                firstMatch.add(Map.of("browserName", "MicrosoftEdge",
                        "ms:edgeOptions", Map.of(
                                "args", chromeArgs,
                                "prefs", Map.of("download_restrictions", 3))));
            }
            if (browserName == null || browserName.equals("firefox")) {
                firstMatch.add(Map.of("browserName", "firefox",
                        "moz:firefoxOptions", Map.of("args", options(), "prefs", FIREFOX_PREFS)));
            }
            return new Session.CapabilitiesRequest(alwaysMatch, firstMatch);
        }

        private LocalWebDriverBiDi launchWebDriver() throws Exception {
            BrowserProcess process;
            int proxyPort;
            String profileDir;
            if (!(config instanceof SshBrowser ssh)) {
                Path scratchDir = crawlController.getScratchDir().getFile().toPath();
                Path localProfileDir = scratchDir.resolve("profile-" + id);
                Files.createDirectories(localProfileDir);
                Files.writeString(localProfileDir.resolve("user.js"), USER_JS);
                process = BrowserProcess.launchLocal(executable(), options(), localProfileDir);
                proxyPort = proxy.getPort();
                profileDir = localProfileDir.toString();
            } else {
                var sshProcess = SshBrowserProcess.launch("ssh", ssh.uri(), executable(), options(), proxy.getPort(),
                        USER_JS);
                process = sshProcess;
                proxyPort = sshProcess.proxyPort();
                profileDir = sshProcess.profileName();
            }

            var alwaysMatch = Map.of("acceptInsecureCerts", true,
                    "proxy", new Session.ProxyConfiguration("manual",
                            "127.0.0.1:" + proxyPort, "127.0.0.1:" + proxyPort));

            List<Map<String,Object>> firstMatch = List.of(
                    Map.of("browserName", "chrome",
                            "goog:chromeOptions", Map.of(
                                    "args", List.of("headless=new", "user-data-dir=" + profileDir,
                                            "proxy-bypass-list=<-loopback>", "hide-scrollbars"),
                                    "prefs", Map.of("download_restrictions", 3))),
                    // Fallback for other browsers
                    Map.of()
            );
            return new LocalWebDriverBiDi(process, new Session.CapabilitiesRequest(alwaysMatch, firstMatch));
        }
    }

    private void schedule(Runnable task, long delaySeconds) {
        try {
            launcher.schedule(task, delaySeconds, TimeUnit.SECONDS);
        } catch (RejectedExecutionException e) {
            // stopping
        }
    }

    private static void closeQuietly(AbstractWebDriverBiDi driver) {
        try {
            driver.close();
        } catch (Exception e) {
            logger.log(WARNING, "Error closing browser", e);
        }
    }

    /**
     * A CrawlURI that's currently loaded as a page in a browser.
     */
    protected record BrowserPage(
            CrawlURI curi,
            IdleBarrier networkActivity,
            WebDriverBiDi webdriver,
            BrowsingContext.Context context,
            ProxyConfiguration.Proxy proxy,
            String userAgent,
            CompletableFuture<Void> downloadStarted,
            UriErrorLoggerModule uriErrorLoggerModule,
            Set<String> unrecordedSubresources
    ) implements Page {

        /**
         * Evaluates JavaScript and returns the result as simple Java objects (numbers, strings, maps, lists).
         */
        @Override
        public <T> T eval(String function, Object... args) {
            return javaValue(webdriver().script()
                    .callFunction(function, sandbox(), true, toLocalValues(args)));
        }

        private Script.ContextTarget sandbox() {
            return new Script.ContextTarget(context(), "heritrix");
        }

        private static List<Script.LocalValue> toLocalValues(Object... args) {
            if (args == null || args.length == 0) return null;
            return Stream.of(args).map(Script.LocalValue::from).toList();
        }

        @SuppressWarnings("unchecked")
        private static <T> T javaValue(Script.EvaluateResult result) {
            if (result instanceof Script.EvaluateResultSuccess success) {
                return (T) success.result().javaValue();
            } else if (result instanceof Script.EvaluateResultException failure) {
                throw new RuntimeException(failure.exceptionDetails().text());
            } else {
                throw new RuntimeException("Unexpected result from script evaluation: " + result);
            }
        }

        @Override
        public <T> T eval(Duration timeout, String function, Object... args) {
            return eval(sandbox(), timeout, function, args);
        }

        @Override
        public <T> T evalUnsandboxed(Duration timeout, String function, Object... args) {
            return eval(new Script.ContextTarget(context(), null), timeout, function, args);
        }

        private <T> T eval(Script.ContextTarget target, Duration timeout, String function, Object... args) {
            var future = webdriver().script()
                    .callFunctionAsync(function, target, true, toLocalValues(args));
            try {
                return javaValue(future.get(timeout.toMillis(), TimeUnit.MILLISECONDS));
            } catch (TimeoutException e) {
                throw new WebDriverTimeoutException("Script took more than " + timeout.toMillis() + " ms");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException cause) throw cause;
                throw new WebDriverException(e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new WebDriverException("Interrupted while running script");
            }
        }

        @Override
        public byte[] screenshot(String mediaType, Double quality) {
            return captureScreenshot(BrowsingContext.Origin.viewport, mediaType, quality, null);
        }

        @Override
        public byte[] screenshotFullPage(String mediaType, Double quality, int maxHeight) {
            // the browser trims the clip to the page's width
            var clip = new BrowsingContext.BoxClipRectangle(0, 0, Integer.MAX_VALUE, maxHeight);
            return captureScreenshot(BrowsingContext.Origin.document, mediaType, quality, clip);
        }

        private byte[] captureScreenshot(BrowsingContext.Origin origin, String mediaType,
                                         Double quality, BrowsingContext.BoxClipRectangle clip) {
            var format = new BrowsingContext.ImageFormat(mediaType, quality);
            String data = webdriver().browsingContext()
                    .captureScreenshot(context(), origin, format, clip).data();
            return Base64.getDecoder().decode(data);
        }

        @Override
        public boolean awaitNetworkIdle() {
            networkActivity().restartIdlePeriod();
            try {
                return networkActivity().awaitIdleFor(Duration.ofMillis(500),
                        Duration.ofSeconds(30));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        @Override
        public void logUriError(URIException e, String link) {
            if (uriErrorLoggerModule != null) uriErrorLoggerModule.logUriError(e, curi.getUURI(), link);
        }
    }
}
