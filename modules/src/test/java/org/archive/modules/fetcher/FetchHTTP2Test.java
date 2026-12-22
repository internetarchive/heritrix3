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
package org.archive.modules.fetcher;

import com.sun.net.httpserver.HttpServer;
import org.archive.bdb.BdbModule;
import org.archive.httpclient.ConfigurableX509TrustManager.TrustLevel;
import org.archive.modules.CrawlMetadata;
import org.archive.modules.CrawlURI;
import org.archive.net.UURIFactory;
import org.archive.spring.ConfigPath;
import org.archive.util.KeyTool;
import org.archive.util.Recorder;
import org.bbottema.javasocksproxyserver.SocksServer;
import org.bbottema.javasocksproxyserver.auth.UsernamePasswordAuthenticator;
import org.eclipse.jetty.alpn.server.ALPNServerConnectionFactory;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.transport.HttpResponse;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http2.HTTP2Connection;
import org.eclipse.jetty.http2.server.HTTP2ServerConnectionFactory;
import org.eclipse.jetty.io.Connection;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.io.EndPoint;
import org.eclipse.jetty.proxy.ProxyHandler;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.Promise;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import javax.net.ServerSocketFactory;

import static org.junit.jupiter.api.Assertions.*;

public class FetchHTTP2Test {
    private static HttpServer server;

    @TempDir
    Path tempDir;
    private BdbModule bdb;
    private BdbCookieStore cookieStore;
    private FetchHTTP2 fetcher;
    private static String baseUrl;
    private Recorder recorder;

    @BeforeAll
    public static void beforeAll() throws IOException {
        InetAddress loopbackAddress = Inet4Address.getLoopbackAddress();
        server = HttpServer.create(new InetSocketAddress(loopbackAddress, 0), -1);
        server.createContext("/", exchange -> {
            if (exchange.getRequestHeaders().containsKey("Via")) {
                exchange.getResponseHeaders().add("Used-Proxy", "true");
            }
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
            exchange.getResponseHeaders().add("Set-Cookie", "foo=bar; Path=/");
            exchange.getResponseHeaders().add("X-snowman",
                    new String("\u2603".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1));
            byte[] body = "Hello World!".getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/gzip", exchange -> {
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            byte[] body = "Hello World!".getBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var gzip = new GZIPOutputStream(exchange.getResponseBody())) {
                gzip.write(body);
            }
            exchange.close();
        });
        server.createContext("/auth-large", exchange -> {
            byte[] body = "x".repeat(32999).getBytes();
            exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"Test\"");
            exchange.sendResponseHeaders(401, body.length);
            try (var stream = exchange.getResponseBody()) {
                stream.write(body);
            }
            exchange.close();
        });
        server.createContext("/auth-status-without-header", exchange -> {
            byte[] body = "hello".getBytes();
            exchange.sendResponseHeaders(401, body.length);
            try (var stream = exchange.getResponseBody()) {
                stream.write(body);
            }
            exchange.close();
        });

        server.start();
        baseUrl = "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() + "/";
    }

    @AfterAll
    public static void afterAll() {
        if (server != null) server.stop(0);
    }

    @BeforeEach
    public void beforeEach() throws IOException {
        cookieStore = new BdbCookieStore();
        bdb = new BdbModule();
        Path cookies = tempDir.resolve("cookies");
        Files.createDirectories(cookies);
        bdb.setDir(new ConfigPath("cookies", cookies.toString()));
        cookieStore.setBdbModule(bdb);
        var serverCache = new DefaultServerCache();
        bdb.start();
        cookieStore.start();
        fetcher = new FetchHTTP2(serverCache, cookieStore);
        fetcher.setUserAgentProvider(new CrawlMetadata());
        recorder = new Recorder(tempDir.toFile(), "temp");
    }

    @AfterEach
    public void afterEach() {
        if (fetcher != null) {
            fetcher.stop();
        }
        if (cookieStore != null) {
            cookieStore.stop();
        }
        if (bdb != null) {
            bdb.close();
        }
        if (recorder != null) {
            recorder.cleanup();
        }
    }

    @Test
    public void test() throws Exception {
        fetcher.start();
        var curi = new CrawlURI(UURIFactory.getInstance(baseUrl));
        curi.setRecorder(recorder);
        fetcher.innerProcess(curi);

        assertEquals(200, curi.getFetchStatus());
        assertEquals(CrawlURI.FetchType.HTTP_GET, curi.getFetchType());
        assertEquals(12, curi.getContentLength());
        assertEquals("text/html; charset=utf-8", curi.getContentType());
        assertEquals("UTF-8", curi.getRecorder().getCharset().name());
        assertEquals(Inet4Address.getLoopbackAddress().getHostAddress(), curi.getServerIP());
        assertEquals("Hello World!", curi.getRecorder().getContentReplayPrefixString(100));
        assertEquals("foo=bar; Path=/", curi.getHttpResponseHeader("Set-Cookie"));
        assertTrue(curi.getFetchBeginTime() > 1);
        assertTrue(curi.getFetchCompletedTime() >= curi.getFetchBeginTime());
        assertNull(curi.getHttpResponseHeader("Used-Proxy"));
        try (var replay = curi.getRecorder().getReplayInputStream()) {
            String recorded = new String(replay.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(recorded.contains("X-snowman: \u2603\r\n"), recorded);
        }
        curi.getRecorder().cleanup();
    }

    @Test
    public void testHttpProxy() throws Exception {
        Server proxyServer = new Server(new InetSocketAddress(Inet4Address.getLoopbackAddress(), 0));
        proxyServer.setHandler(new ProxyHandler.Forward());
        proxyServer.start();
        try {
            var proxyPort = ((ServerConnector) proxyServer.getConnectors()[0]).getLocalPort();
            fetcher.setHttpProxyHost(Inet4Address.getLoopbackAddress().getHostAddress());
            fetcher.setHttpProxyPort(proxyPort);
            fetcher.start();
            var curi = new CrawlURI(UURIFactory.getInstance(baseUrl));
            curi.setRecorder(recorder);
            fetcher.innerProcess(curi);
            assertEquals("true", curi.getHttpResponseHeader("Used-Proxy"));
            assertEquals(200, curi.getFetchStatus());
            assertEquals("Hello World!", curi.getRecorder().getContentReplayPrefixString(100));
            assertNull(curi.getServerIP());
        } finally {
            proxyServer.stop();
        }
    }

    @Test
    public void testSocksProxy() throws Exception {
        int socksPort;
        try (ServerSocket socket = new ServerSocket(0, 0, Inet4Address.getLoopbackAddress())) {
            socksPort = socket.getLocalPort();
        }
        SocksServer socksServer = new SocksServer(socksPort);
        socksServer.setAuthenticator(new UsernamePasswordAuthenticator(false) {
            @Override
            public boolean validate(String username, String password) {
                return "user".equals(username) && "pass".equals(password);
            }
        });

        CompletableFuture<Void> socksServerStartedFuture = new CompletableFuture<>();
        socksServer.setFactory(new ServerSocketFactory() {
            final ServerSocketFactory defaultSocketFactory = ServerSocketFactory.getDefault();

            @Override
            public ServerSocket createServerSocket(int port) throws IOException {
                return createServerSocket(port, -1);
            }

            @Override
            public ServerSocket createServerSocket(int port, int backlog) throws IOException {
                return createServerSocket(port, backlog, null);
            }

            @Override
            public ServerSocket createServerSocket(int port, int backlog, InetAddress ifAddress) throws IOException {
                try {
                    ServerSocket serverSocket = defaultSocketFactory.createServerSocket(port, backlog, ifAddress);
                    socksServerStartedFuture.complete(null);
                    return serverSocket;
                } catch (Throwable e) {
                    socksServerStartedFuture.completeExceptionally(e);
                    throw e;
                }
            }
        });
        socksServer.start();
        socksServerStartedFuture.get(30, TimeUnit.SECONDS);

        try {
            String socksHost = Inet4Address.getLoopbackAddress().getHostAddress();
            var serverCache = new DefaultServerCache();
            fetcher.stop();
            fetcher = new FetchHTTP2(serverCache, cookieStore) {
                @Override
                protected void resolveSocketAddress(String host, int port, Map<String, Object> context,
                                                    Promise<List<InetSocketAddress>> promise) {
                    if (socksHost.equals(host) && socksPort == port) {
                        promise.succeeded(List.of(new InetSocketAddress(Inet4Address.getLoopbackAddress(), port)));
                    } else {
                        promise.failed(new UnknownHostException("Blocked resolution for " + host + ":" + port));
                    }
                }
            };
            fetcher.setUserAgentProvider(new CrawlMetadata());

            fetcher.setSocksProxyHost(socksHost);
            fetcher.setSocksProxyPort(socksPort);
            fetcher.setSocksProxyUsername("user");
            fetcher.setSocksProxyPassword("pass");
            fetcher.start();

            var curi = new CrawlURI(UURIFactory.getInstance("http://localhost:" + server.getAddress().getPort() + "/"));
            curi.setRecorder(recorder);
            fetcher.innerProcess(curi);

            assertEquals(200, curi.getFetchStatus());
            assertEquals("Hello World!", curi.getRecorder().getContentReplayPrefixString(100));
            assertNull(curi.getServerIP());
        } finally {
            socksServer.stop();
        }
    }

    @Test
    public void testGzipEncoding() throws Exception {
        fetcher.start();
        var curi = new CrawlURI(UURIFactory.getInstance(baseUrl + "gzip"));
        curi.setRecorder(recorder);
        fetcher.innerProcess(curi);
        assertEquals(200, curi.getFetchStatus());
        assertEquals(CrawlURI.FetchType.HTTP_GET, curi.getFetchType());
        assertEquals(32, curi.getContentLength());
        assertEquals("text/plain", curi.getContentType());
        assertEquals("gzip", curi.getRecorder().getContentEncoding());
        assertEquals("Hello World!", curi.getRecorder().getContentReplayPrefixString(100));
        curi.getRecorder().cleanup();
    }

    // #714 org.eclipse.jetty.client.HttpResponseException: HTTP protocol violation: Authentication challenge without WWW-Authenticate header
    @Test
    public void testAuthStatusWithoutWwwAuthenticateHeader() throws Exception {
        fetcher.start();
        var curi = new CrawlURI(UURIFactory.getInstance(baseUrl + "auth-status-without-header"));
        curi.setRecorder(recorder);
        fetcher.innerProcess(curi);
        assertEquals(401, curi.getFetchStatus());
        curi.getRecorder().cleanup();
    }

    // #717 java.lang.IllegalArgumentException: Buffering capacity 16384 exceeded
    @Test
    public void testAuthLargeBody() throws Exception {
        fetcher.start();
        var curi = new CrawlURI(UURIFactory.getInstance(baseUrl + "auth-large"));
        curi.setRecorder(recorder);
        fetcher.innerProcess(curi);
        assertEquals(401, curi.getFetchStatus());
        curi.getRecorder().cleanup();
    }

    // #718 java.lang.IllegalArgumentException: Invalid URI host: null (authority: doesnotexist_a_b.example.com)
    @Test
    public void testUnderscoreHost() throws Exception {
        fetcher.start();
        var curi = new CrawlURI(UURIFactory.getInstance("http://doesnotexist_a_b.example.com/"));
        curi.setRecorder(recorder);
        fetcher.innerProcess(curi);
        assertEquals(-2, curi.getFetchStatus());
        curi.getRecorder().cleanup();
    }

    @Test
    public void testAuthorityOmitsDefaultPort() throws Exception {
        var sslContextFactory = createServerSslContextFactory();
        var httpsConfig = createHttpsConfig();
        var alpn = new ALPNServerConnectionFactory("h2");
        var loopback = Inet4Address.getLoopbackAddress();
        Server jetty = new Server();
        var httpConnector = new ServerConnector(jetty);
        httpConnector.setHost(loopback.getHostAddress());
        var httpsConnector = new ServerConnector(jetty,
                new SslConnectionFactory(sslContextFactory, alpn.getProtocol()), alpn,
                new HTTP2ServerConnectionFactory(httpsConfig));
        httpsConnector.setHost(loopback.getHostAddress());
        jetty.addConnector(httpConnector);
        jetty.addConnector(httpsConnector);
        jetty.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(Request request, Response response, Callback callback) {
                Content.Sink.write(response, true, request.getConnectionMetaData().getHttpVersion()
                        + " " + request.getHttpURI().getAuthority(), callback);
                return true;
            }
        });
        jetty.start();
        try {
            fetcher = new FetchHTTP2(new DefaultServerCache(), cookieStore) {
                @Override
                protected HttpClient createHttpClient(AbstractCookieStore cookieStore) {
                    HttpClient client = super.createHttpClient(cookieStore);
                    client.getSslContextFactory().setTrustAll(true);
                    client.getSslContextFactory().setEndpointIdentificationAlgorithm(null);
                    return client;
                }

                @Override
                protected void resolveSocketAddress(String host, int port, Map<String, Object> context,
                                                    Promise<List<InetSocketAddress>> promise) {
                    var connector = port == 80 || port == 8080 ? httpConnector : httpsConnector;
                    promise.succeeded(List.of(new InetSocketAddress(loopback,
                            connector.getLocalPort())));
                }
            };
            fetcher.setUserAgentProvider(new CrawlMetadata());
            fetcher.start();

            assertEquals("HTTP/1.1 localhost", fetchBody("http://localhost/"));
            assertEquals("HTTP/1.1 localhost:8080", fetchBody("http://localhost:8080/"));
            assertEquals("HTTP/2.0 localhost", fetchBody("https://localhost/"));
            assertEquals("HTTP/2.0 localhost:8443", fetchBody("https://localhost:8443/"));
        } finally {
            jetty.stop();
        }
    }

    @Test
    public void testSslTrustLevel() throws Exception {
        var sslContextFactory = createServerSslContextFactory();
        var httpsConfig = createHttpsConfig();
        Server jetty = new Server();
        var httpsConnector = new ServerConnector(jetty, sslContextFactory,
                new HttpConnectionFactory(httpsConfig));
        httpsConnector.setHost(Inet4Address.getLoopbackAddress().getHostAddress());
        jetty.addConnector(httpsConnector);
        jetty.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(Request request, Response response, Callback callback) {
                Content.Sink.write(response, true, "ok", callback);
                return true;
            }
        });
        jetty.start();
        try {
            // the certificate is self-signed and for localhost
            assertEquals(200, fetchStatus(TrustLevel.OPEN, "https://localhost/", httpsConnector));
            assertEquals(200,
                    fetchStatus(TrustLevel.OPEN, "https://other.invalid/", httpsConnector));
            assertEquals(200,
                    fetchStatus(TrustLevel.LOOSE, "https://other.invalid/", httpsConnector));
            assertEquals(FetchStatusCodes.S_SSL_ERROR,
                    fetchStatus(TrustLevel.NORMAL, "https://localhost/", httpsConnector));
            assertEquals(FetchStatusCodes.S_SSL_ERROR,
                    fetchStatus(TrustLevel.STRICT, "https://localhost/", httpsConnector));
        } finally {
            jetty.stop();
        }
    }

    @Test
    public void testFallbackToHttp1OnInvalidHttp2Header() throws Exception {
        var httpsConfig = createHttpsConfig();
        var alpn = new ALPNServerConnectionFactory("h2", "http/1.1");
        var http2 = new HTTP2ServerConnectionFactory(httpsConfig) {
            @Override
            public Connection newConnection(Connector connector, EndPoint endPoint) {
                var connection = (HTTP2Connection) super.newConnection(connector, endPoint);
                // let the server send invalid headers
                connection.getSession().getGenerator().getHpackEncoder().setValidateEncoding(false);
                return connection;
            }
        };
        Server jetty = new Server();
        var connector = new ServerConnector(jetty,
                new SslConnectionFactory(createServerSslContextFactory(), alpn.getProtocol()),
                alpn, http2, new HttpConnectionFactory(httpsConfig));
        connector.setHost(Inet4Address.getLoopbackAddress().getHostAddress());
        jetty.addConnector(connector);
        var requests = new CopyOnWriteArrayList<String>();
        jetty.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(Request request, Response response, Callback callback) {
                String path = request.getHttpURI().getPath();
                requests.add(request.getConnectionMetaData().getHttpVersion() + " " + path);
                if (path.equals("/invalid")) response.getHeaders().put("X-test", " leading space");
                Content.Sink.write(response, true, "ok", callback);
                return true;
            }
        });
        jetty.start();
        try {
            String baseUrl = "https://127.0.0.1:" + connector.getLocalPort();
            fetcher.start();

            assertEquals("ok", fetchBody(baseUrl + "/before"));

            var curi = new CrawlURI(UURIFactory.getInstance(baseUrl + "/invalid"));
            curi.setRecorder(recorder);
            fetcher.innerProcess(curi);
            assertEquals(200, curi.getFetchStatus());
            assertEquals("leading space", curi.getHttpResponseHeader("X-test"));
            assertEquals("ok", recorder.getContentReplayPrefixString(100));
            assertFalse(curi.getAnnotations().contains("h2"));
            assertTrue(curi.getNonFatalFailures().isEmpty());
            try (var replay = recorder.getRecordedOutput().getReplayInputStream()) {
                String recorded = new String(replay.readAllBytes(), StandardCharsets.ISO_8859_1);
                assertEquals(0, recorded.lastIndexOf("GET /invalid HTTP/1.1\r\n"), recorded);
            }

            assertEquals("ok", fetchBody(baseUrl + "/after"));
            assertEquals(List.of(
                "HTTP/2.0 /before",  // initial request should use h2
                "HTTP/2.0 /invalid", // this one fails parsing
                "HTTP/1.1 /invalid", // fallback to HTTP/1.1
                "HTTP/1.1 /after"),  // subsequent requests to same servers should also use HTTP/1.1
                requests);
        } finally {
            jetty.stop();
        }
    }

    private SslContextFactory.Server createServerSslContextFactory() throws Exception {
        String password = "password";
        Path keystore = tempDir.resolve("keystore");
        KeyTool.main(new String[]{"-keystore", keystore.toString(), "-storepass", password,
                "-keypass", password, "-alias", "jetty", "-genkey", "-keyalg", "EC",
                "-dname", "CN=localhost", "-validity", "3650"});
        var sslContextFactory = new SslContextFactory.Server();
        sslContextFactory.setKeyStorePath(keystore.toString());
        sslContextFactory.setKeyStorePassword(password);
        return sslContextFactory;
    }

    private static HttpConfiguration createHttpsConfig() {
        var httpsConfig = new HttpConfiguration();
        var customizer = new SecureRequestCustomizer();
        customizer.setSniHostCheck(false);
        httpsConfig.addCustomizer(customizer);
        return httpsConfig;
    }

    private int fetchStatus(TrustLevel trustLevel, String url, ServerConnector connector)
            throws Exception {
        fetcher.stop();
        fetcher = new FetchHTTP2(new DefaultServerCache(), cookieStore) {
            @Override
            protected void resolveSocketAddress(String host, int port, Map<String, Object> context,
                                                Promise<List<InetSocketAddress>> promise) {
                promise.succeeded(List.of(new InetSocketAddress(
                        Inet4Address.getLoopbackAddress(), connector.getLocalPort())));
            }
        };
        fetcher.setUserAgentProvider(new CrawlMetadata());
        fetcher.setSslTrustLevel(trustLevel);
        fetcher.start();
        var curi = new CrawlURI(UURIFactory.getInstance(url));
        curi.setRecorder(recorder);
        fetcher.innerProcess(curi);
        return curi.getFetchStatus();
    }

    private String fetchBody(String url) throws Exception {
        var curi = new CrawlURI(UURIFactory.getInstance(url));
        curi.setRecorder(recorder);
        fetcher.innerProcess(curi);
        assertEquals(200, curi.getFetchStatus(), url);
        return curi.getRecorder().getContentReplayPrefixString(100);
    }

    @Test
    public void testAltSvcWithoutMaxAgeDefaultsTo24Hours() throws Exception {
        fetcher.start();
        fetcher.setUseHTTP3(true);
        var curi = new CrawlURI(UURIFactory.getInstance("https://example.com/"));
        var response = new HttpResponse(fetcher.httpClient.newRequest("https://example.com/"));
        response.headers(headers -> headers.put(HttpHeader.ALT_SVC, "h3=\":443\""));
        long before = System.currentTimeMillis();
        fetcher.handleAltSvcHeader(curi, response);
        var crawlServer = fetcher.serverCache.getServerFor(curi.getUURI());
        assertEquals(443, crawlServer.getHttp3AltSvcPort());
        assertTrue(crawlServer.getHttp3AltSvcExpiry() >= before + 24 * 60 * 60 * 1000L);
    }
}
