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

import org.archive.net.UURI;
import org.archive.url.URIException;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.output.NullOutputStream;
import org.apache.http.client.CookieStore;
import org.apache.http.cookie.Cookie;
import org.apache.http.impl.cookie.BasicClientCookie;
import org.archive.httpclient.ConfigurableX509TrustManager;
import org.archive.httpclient.ConfigurableX509TrustManager.TrustLevel;
import org.archive.io.RecorderLengthExceededException;
import org.archive.io.RecorderTimeoutException;
import org.archive.modules.CrawlURI;
import org.archive.modules.Processor;
import org.archive.modules.net.CrawlHost;
import org.archive.modules.net.CrawlServer;
import org.archive.modules.net.ServerCache;
import org.archive.util.Recorder;
import org.eclipse.jetty.alpn.client.ALPNClientConnection;
import org.eclipse.jetty.client.*;
import org.eclipse.jetty.client.ProxyConfiguration.Proxy;
import org.eclipse.jetty.client.transport.HttpClientConnectionFactory;
import org.eclipse.jetty.client.transport.HttpClientTransportDynamic;
import org.eclipse.jetty.http.*;
import org.eclipse.jetty.http.HttpCookie;
import org.eclipse.jetty.http2.client.HTTP2Client;
import org.eclipse.jetty.http2.client.transport.ClientConnectionFactoryOverHTTP2;
import org.eclipse.jetty.http2.hpack.HpackException;
import org.eclipse.jetty.http3.client.HTTP3Client;
import org.eclipse.jetty.http3.client.HTTP3ClientQuicConfiguration;
import org.eclipse.jetty.http3.client.transport.ClientConnectionFactoryOverHTTP3;
import org.eclipse.jetty.io.ClientConnectionFactory;
import org.eclipse.jetty.io.ClientConnector;
import org.eclipse.jetty.io.Connection;
import org.eclipse.jetty.io.EndPoint;
import org.eclipse.jetty.quic.quiche.client.QuicheClientQuicConfiguration;
import org.eclipse.jetty.quic.quiche.client.QuicheTransport;
import org.eclipse.jetty.quic.quiche.jna.LibQuiche;
import org.eclipse.jetty.util.Promise;
import org.eclipse.jetty.util.SocketAddressResolver;
import org.eclipse.jetty.util.URIUtil;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.Lifecycle;

import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManager;

import static org.archive.modules.fetcher.FetchErrors.LENGTH_TRUNC;
import static org.archive.modules.fetcher.FetchErrors.TIMER_TRUNC;
import static org.archive.modules.fetcher.FetchStatusCodes.S_DOMAIN_PREREQUISITE_FAILURE;

/**
 * HTTP Fetcher that uses Jetty HttpClient to support HTTP/2 and HTTP/3.
 * <p>
 * Does not record the original on-the-wire HTTP messages but instead a simplified HTTP/1.1
 * representation without transfer encoding.
 * <p>
 * <b>Note:</b> The WARC standard (as of version 1.1) does not specify how to record HTTP/2 or HTTP/3 messages.
 * If you want to stay within the bounds of the base WARC standard without extensions, or want to ensure the exact
 * bytes of the HTTP network message are recorded, you may prefer to use {@link FetchHTTP}.
 */
public class FetchHTTP2 extends Processor implements Lifecycle, InitializingBean {
    private static final Logger logger = Logger.getLogger(FetchHTTP2.class.getName());
    protected HttpClient httpClient;
    protected final ServerCache serverCache;
    protected final AbstractCookieStore cookieStore;
    protected String digestAlgorithm = "sha1";
    protected boolean useHTTP2 = true;
    protected boolean useHTTP3 = false;
    protected TrustLevel sslTrustLevel = TrustLevel.OPEN;
    private final Map<ProxySettings, Proxy> proxies = new ConcurrentHashMap<>();

    public FetchHTTP2(@Autowired ServerCache serverCache, @Autowired(required = false) AbstractCookieStore cookieStore) {
        this.serverCache = serverCache;
        this.cookieStore = cookieStore;
    }

    @Override
    public void afterPropertiesSet() throws Exception {
        if (useHTTP3) {
            // Make sure the native library actually loads, as we don't ship it by default
            // or, we may be on platform the jetty project doesn't have a binary for.
            try {
                LibQuiche.INSTANCE.quiche_version();
            } catch (UnsatisfiedLinkError | NoClassDefFoundError e) {
                String hint;
                if (getClass().getResource(
                        "/META-INF/maven/org.mortbay.jetty.quiche/jetty-quiche-native/pom.xml") != null) {
                    hint = "jetty-quiche-native may not have been compiled for this platform.";
                } else {
                    hint = "Try downloading jetty-quiche-native and placing it in Heritrix's lib directory: " +
                           "https://repo1.maven.org/maven2/org/mortbay/jetty/quiche/jetty-quiche-native/" +
                           LibQuiche.EXPECTED_QUICHE_VERSION + "/jetty-quiche-native-" +
                           LibQuiche.EXPECTED_QUICHE_VERSION + ".jar";
                }
                logger.log(Level.WARNING, "Failed to load LibQuiche, disabling HTTP/3. " + hint, e);
                useHTTP3 = false;
            }
        }
    }

    protected HttpClient createHttpClient(AbstractCookieStore cookieStore) {
        var sslContextFactory = createSslContextFactory();
        var connector = new ClientConnector();
        connector.setSslContextFactory(sslContextFactory);
        var connectionFactories = new ArrayList<ClientConnectionFactory.Info>();

        // HTTP/2: always use if available (negotiated via ALPN)
        if (useHTTP2) {
            var http2Client = new HTTP2Client(connector);
            connectionFactories.add(new ClientConnectionFactoryOverHTTP2.HTTP2(http2Client));
        }

        // HTTP/1.1: fallback if HTTP/2 is not available
        connectionFactories.add(HttpClientConnectionFactory.HTTP11);

        // HTTP/3: jetty can't auto-negotiate it, so we make it the lowest priority here
        // but later use request.version(HTTP3) for servers that have sent us an Alt-Svc header
        if (useHTTP3) {
            var quicConfig = HTTP3ClientQuicConfiguration.configure(new QuicheClientQuicConfiguration());
            var http3Client = new HTTP3Client(quicConfig, connector);
            connectionFactories.add(new ClientConnectionFactoryOverHTTP3.HTTP3(http3Client,
                    new QuicheTransport(quicConfig)));
        }

        var transport = new HttpClientTransportHttp11Fallback(connector, connectionFactories.toArray(new ClientConnectionFactory.Info[0]));
        HttpClient httpClient = new HttpClient(transport);
        httpClient.setFollowRedirects(false); // we handle redirects ourselves
        httpClient.setDestinationIdleTimeout(5 * 60 * 1000);
        httpClient.setConnectTimeout(20 * 1000);
        httpClient.setMaxConnectionsPerDestination(6);
        if (serverCache != null) {
            httpClient.setSocketAddressResolver(this::resolveSocketAddress);
        }
        if (cookieStore != null) httpClient.setHttpCookieStore(new CookieStoreAdaptor(cookieStore));
        return httpClient;
    }

    private SslContextFactory.Client createSslContextFactory() {
        var sslContextFactory = new SslContextFactory.Client();
        if (sslTrustLevel != TrustLevel.STRICT) {
            sslContextFactory.setEndpointIdentificationAlgorithm(null);
        }
        if (sslTrustLevel == TrustLevel.OPEN) {
            sslContextFactory.setTrustAll(true);
        } else if (sslTrustLevel == TrustLevel.LOOSE) {
            try {
                SSLContext sslContext = SSLContext.getInstance("TLS");
                sslContext.init(null, new TrustManager[]{
                        new ConfigurableX509TrustManager(TrustLevel.LOOSE)}, null);
                sslContextFactory.setSslContext(sslContext);
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Failed to set up the SSL trust level", e);
            }
        }
        return sslContextFactory;
    }

    /**
     * Resolves a socket address using the ServerCache (instead of a live DNS query).
     */
    protected void resolveSocketAddress(String host, int port, Map<String, Object> context,
                                        Promise<List<InetSocketAddress>> promise) {
        CrawlHost crawlHost = serverCache.getHostFor(host);
        if (crawlHost != null && crawlHost.getIP() != null) {
            var ip = crawlHost.getIP();
            if (!ip.getHostName().equals(host)) {
                // The host part of the address in serverCache can be a resolved CNAME so we need to set it back the
                // original host to avoid this:
                // javax.net.ssl.SSLHandshakeException: No subject alternative DNS name matching ${ip.hostName} found.
                try {
                    ip = InetAddress.getByAddress(host, crawlHost.getIP().getAddress());
                } catch (UnknownHostException e) {
                    promise.failed(e);
                    return;
                }
            }
            promise.succeeded(List.of(new InetSocketAddress(ip, port)));
        } else {
            // If we don't have a cached IP address, fallback to the default async resolver.
            new SocketAddressResolver.Async(httpClient.getExecutor(), httpClient.getScheduler(),
                    httpClient.getAddressResolutionTimeout()).resolve(host, port, context, promise);
        }
    }

    @Override
    protected boolean shouldProcess(CrawlURI curi) {
        String scheme = curi.getUURI().getScheme();
        if (!scheme.equals("http") && !scheme.equals("https")) return false;

        CrawlHost host = serverCache.getHostFor(curi.getUURI());
        if (host.getIP() == null && host.hasBeenLookedUp()) {
            curi.setFetchStatus(S_DOMAIN_PREREQUISITE_FAILURE);
            return false;
        }

        return true;
    }

    @Override
    protected void innerProcess(CrawlURI curi) throws InterruptedException {
        var listener = new InputStreamResponseListener();

        var recorder = curi.getRecorder();
        beginRecording(curi, recorder);

        try {
            Request request = createRequest(curi);
            request.send(listener);
            Response response;
            try {
                response = listener.get(getTimeoutSeconds(), TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof HpackException) {
                    // If the server sent an invalid HTTP/2 header, downgrade server to HTTP/1.1
                    // For example some servers send header values starting with spaces, which
                    // browsers accept, but Jetty refuses.
                    logger.info(curi + ": falling back to HTTP/1.1 for server: " + e.getCause());
                    serverCache.getServerFor(curi.getUURI()).setHttp1Only(true);

                    // Retry request with HTTP/1.1
                    listener = new InputStreamResponseListener();
                    request = createRequest(curi);
                    request.send(listener);
                    response = listener.get(getTimeoutSeconds(), TimeUnit.SECONDS);
                } else {
                    throw e;
                }
            }
            recordRequest(request, recorder);
            handleAltSvcHeader(curi, response);
            curi.getRecorder().inputWrap(null);
            updateCrawlURIWithResponseHeader(curi, response);
            recordResponse(response, recorder, listener);
        } catch (RecorderTimeoutException ex) {
            curi.getAnnotations().add(TIMER_TRUNC);
        } catch (RecorderLengthExceededException ex) {
            curi.getAnnotations().add(LENGTH_TRUNC);
        } catch (TimeoutException | ExecutionException | IOException e) {
            if (logger.isLoggable(Level.INFO)) {
                logger.info(curi + ": " + e);
            }
            curi.getNonFatalFailures().add(e);
            if (e instanceof TimeoutException) {
                curi.setFetchStatus(FetchStatusCodes.S_TIMEOUT);
            } else if (e instanceof SSLHandshakeException
                       || e.getCause() instanceof SSLHandshakeException) {
                curi.setFetchStatus(FetchStatusCodes.S_SSL_ERROR);
            } else {
                curi.setFetchStatus(FetchStatusCodes.S_CONNECT_FAILED);
            }
        } finally {
            IOUtils.closeQuietly(listener.getInputStream());
            recorder.close();
            recorder.closeRecorders();
            updateCrawlURIOnCompletion(curi, recorder);
        }
    }

    private Request createRequest(CrawlURI curi) throws URIException {
        UURI uuri = curi.getUURI();
        // newRequest() calls Java's URI.create() which rejects some UURIs, so instead pass a dummy value
        // and then override all the components
        Request request = httpClient.newRequest("http://dummy")
                .scheme(uuri.getScheme())
                .host(uuri.getHost())
                .port(URIUtil.normalizePortForScheme(uuri.getScheme(), uuri.getPort()))
                .path(new String(uuri.getRawPathQuery()))
                .timeout(getTimeoutSeconds(), TimeUnit.SECONDS)
                .method(curi.getFetchType() == CrawlURI.FetchType.HTTP_POST ? HttpMethod.POST : HttpMethod.GET)
                .agent(getUserAgentProvider().getUserAgent())
                .tag(getProxy());
        CrawlServer crawlServer = serverCache.getServerFor(uuri);
        if (!uuri.getScheme().equals("https") || crawlServer.isHttp1Only()) {
            request.version(HttpVersion.HTTP_1_1);
        } else if (useHTTP3 && curi.getFetchAttempts() == 0) {
            // use HTTP/3 if we've seen an Alt-Svc header
            int http3Port = crawlServer.getHttp3AltSvcPort();
            if (http3Port > 0) {
                // TODO: Support alternate Alt-Svc ports for HTTP/3.
                //   Tricky to do because we need to preserve the original request URI.
                //   Maybe changing the port in resolveSocketAddress() would work?
                if (http3Port == uuri.getPort() || (uuri.getPort() == -1 && http3Port == 443)) {
                    request.version(HttpVersion.HTTP_3);
                }
            }
        }
        return request;
    }

    public String getHttpProxyHost() {
        return (String) kp.get("httpProxyHost");
    }
    /**
     * Proxy host IP (set only if needed).
     */
    public void setHttpProxyHost(String host) {
        kp.put("httpProxyHost",host);
    }

    public Integer getHttpProxyPort() {
        return (Integer) kp.get("httpProxyPort");
    }
    /**
     * Proxy port (set only if needed).
     */
    public void setHttpProxyPort(Integer port) {
        kp.put("httpProxyPort", port);
    }

    public String getSocksProxyHost() {
        return (String) kp.get("socksProxyHost");
    }

    /**
     * Sets a SOCKS5 proxy host to use. This will override any set HTTP proxy.
     */
    public void setSocksProxyHost(String socksProxyHost) {
        kp.put("socksProxyHost", socksProxyHost);
    }

    public Integer getSocksProxyPort() {
        return (Integer) kp.get("socksProxyPort");
    }
    /**
     * Sets a SOCKS5 proxy port to use.
     */
    public void setSocksProxyPort(Integer socksProxyPort) {
        kp.put("socksProxyPort", socksProxyPort);
    }

    public String getSocksProxyUsername() {
        return (String) kp.get("socksProxyUsername");
    }

    /**
     * Sets a SOCKS5 proxy username to use (enables username/password authentication).
     */
    public void setSocksProxyUsername(String socksProxyUsername) {
        kp.put("socksProxyUsername", socksProxyUsername);
    }

    public String getSocksProxyPassword() {
        return (String) kp.get("socksProxyPassword");
    }

    /**
     * Sets a SOCKS5 proxy password to use (enables username/password authentication).
     */
    public void setSocksProxyPassword(String socksProxyPassword) {
        kp.put("socksProxyPassword", socksProxyPassword);
    }

    public Proxy getProxy() {
        ProxySettings settings = getProxySettings();
        if (settings == null) return null;
        return proxies.computeIfAbsent(settings, this::createProxy);
    }

    private ProxySettings getProxySettings() {
        String socksHost = getSocksProxyHost();
        Integer socksPort = getSocksProxyPort();
        if (socksHost != null && socksPort != null) {
            return new SocksProxySettings(socksHost, socksPort, getSocksProxyUsername(), getSocksProxyPassword());
        }
        String host = getHttpProxyHost();
        Integer port = getHttpProxyPort();
        if (host != null && port != null) {
            return new HttpProxySettings(host, port);
        }
        return null;
    }

    private Proxy createProxy(ProxySettings settings) {
        Proxy proxy = settings.createProxy();
        httpClient.getProxyConfiguration().addProxy(proxy);
        return proxy;
    }

    private interface ProxySettings {
        Proxy createProxy();
    }

    private record HttpProxySettings(String host, int port) implements ProxySettings {
        @Override
        public Proxy createProxy() {
            return new HttpProxy(host(), port()) {
                @Override
                public boolean matches(Origin origin) {
                    return origin.getTag() == this;
                }
            };
        }
    }

    private record SocksProxySettings(String host, int port, String username, String password) implements ProxySettings {
        @Override
        public Proxy createProxy() {
            Socks5Proxy proxy = new Socks5Proxy(host(), port()) {
                @Override
                public boolean matches(Origin origin) {
                    return origin.getTag() == this;
                }
            };
            if (username() != null && password() != null) {
                proxy.putAuthenticationFactory(new Socks5.UsernamePasswordAuthenticationFactory(username(), password()));
            }
            return proxy;
        }
    }

    /**
     * Handles the Alt-Svc HTTP header to enable HTTP/3 alternative service.
     * Does nothing if useHTTP3 is disabled.
     */
    void handleAltSvcHeader(CrawlURI curi, Response response) {
        if (!useHTTP3) return;
        if (!curi.getUURI().getScheme().equals("https")) return;

        HttpField field = response.getHeaders().getField(HttpHeader.ALT_SVC);
        if (field == null) return;
        CrawlServer crawlServer = serverCache.getServerFor(curi.getUURI());
        for (String value : field.getValueList()) {
            if (value.equals("clear")) {
                crawlServer.clearAltSvc();
                continue;
            }
            // Parse ;foo=bar parameters
            var parameters = new HashMap<String, String>();
            String valueWithoutParameters = HttpField.getValueParameters(value, parameters);

            // Split protocol-id=altAuthority
            var alternative = HttpField.NAME_VALUE_TOKENIZER.tokenize(valueWithoutParameters);
            if (!alternative.hasNext()) continue;
            String protocolId = alternative.next();
            if (!alternative.hasNext()) continue;
            String altAuthority = alternative.next();

            // We're only interested in HTTP/3 currently
            if (!protocolId.equals("h3")) continue;

            // Parse host:port
            int colon = altAuthority.lastIndexOf(':');
            if (colon < 0) continue;

            // For IPv6 addresses, check if this is an actual port separator
            if (altAuthority.indexOf('[') >= 0) {
                // This might be IPv6 format: [2001:db8::1]:8080
                int closeBracket = altAuthority.lastIndexOf(']');
                if (closeBracket < 0 || colon <= closeBracket) continue;
            }

            String host = altAuthority.substring(0, colon);
            int port;
            try {
                port = Integer.parseInt(altAuthority.substring(colon + 1));
            } catch (NumberFormatException e) {
                continue;
            }

            // Currently, we don't support alternative hosts as we'd don't have their DNS resolved
            try {
                if (!host.isEmpty() && !host.equals(curi.getUURI().getHost())) {
                    continue;
                }
            } catch (URIException e) {
                return;
            }

            // Browsers only allow privileged ports, so let's do that too
            if (port < 1 || port >= 1024) continue;

            // Calculate the expiry time (default 24 hours)
            long maxAgeSeconds = 24 * 60 * 60;
            String maParameter = parameters.get("ma");
            if (maParameter != null) {
                try {
                    maxAgeSeconds = Long.parseLong(maParameter);
                } catch (NumberFormatException e) {
                    // ignore
                }
                if (maxAgeSeconds < 0) maxAgeSeconds = 24 * 60 * 60;
            }
            long expiryMillis = System.currentTimeMillis() + maxAgeSeconds * 1000;
            crawlServer.setHttp3AltSvc(port, expiryMillis);
            break; // we only support one alt-svc entry for now
        }
    }

    /**
     * Reconstructs the HTTP request and records it.
     */
    public static void recordRequest(Request request, Recorder recorder) throws IOException {
        String target = request.getPath();
        if (request.getQuery() != null) target += "?" + request.getQuery();
        String recordVersion = request.getVersion().equals(HttpVersion.HTTP_1_0) ? "HTTP/1.0" : "HTTP/1.1";
        String requestHeader = request.getMethod() + " " + target + " " + recordVersion + "\r\n" + request.getHeaders().asString();
        recorder.outputWrap(NullOutputStream.INSTANCE).write(requestHeader.getBytes(StandardCharsets.ISO_8859_1));
    }

    /**
     * Reconstructs the HTTP response and records it.
     */
    private static void recordResponse(Response response, Recorder recorder, InputStreamResponseListener listener) throws IOException {
        String header = formatResponseHeader(response);
        try (var responseRecorder = recorder.getRecordedInput().asOutputStream()) {
            responseRecorder.write(header.getBytes(StandardCharsets.ISO_8859_1));
            try (InputStream inputStream = listener.getInputStream()) {
                inputStream.transferTo(responseRecorder);
            }
        }
    }

    public static String formatResponseHeader(Response response) {
        // Since the transfer encoding has been decoded, we need to remove the header
        HttpFields headers = HttpFields.build(response.getHeaders())
                .remove(EnumSet.of(HttpHeader.TRANSFER_ENCODING));
        String recordVersion = response.getVersion().equals(HttpVersion.HTTP_1_0) ? "HTTP/1.0" : "HTTP/1.1";
        String reason = response.getReason() == null ? "" : response.getReason();
        String header = recordVersion + " " + response.getStatus() + " " + reason + "\r\n" +
                headers.asString();
        return header;
    }

    /**
     * Updates the CrawlURI with details from the HTTP response header.
     */
    public void updateCrawlURIWithResponseHeader(CrawlURI curi, Response response) {
        // Status
        curi.setFetchStatus(response.getStatus());

        // Server IP address
        var socketAddress = (InetSocketAddress) response.getRequest().getConnection().getRemoteSocketAddress();
        if (socketAddress != null && !(response.getRequest().getTag() instanceof Proxy)) {
            curi.setServerIP(socketAddress.getAddress().getHostAddress());
        }

        // Request method
        if (curi.getFetchType() != CrawlURI.FetchType.HTTP_POST) {
            curi.setFetchType(CrawlURI.FetchType.HTTP_GET);
        }

        // Content-Type
        String contentType = response.getHeaders().getLast(HttpHeader.CONTENT_TYPE);
        curi.setContentType(contentType);
        Charset charset = StandardCharsets.ISO_8859_1;
        if (contentType != null) {
            String charsetName = MimeTypes.getCharsetFromContentType(contentType);
            if (charsetName != null) {
                try {
                    charset = Charset.forName(charsetName);
                } catch (IllegalCharsetNameException | UnsupportedCharsetException e) {
                    // ignore
                }
            }
        }
        curi.getRecorder().setCharset(charset);

        // Content-Encoding
        String contentEncoding = response.getHeaders().getLast(HttpHeader.CONTENT_ENCODING);
        if (contentEncoding != null) {
            try {
                curi.getRecorder().setContentEncoding(contentEncoding);
            } catch (IllegalArgumentException e) {
                curi.getAnnotations().add("unsatisfiableContentEncoding:" + contentEncoding);
            }
        }

        // Response headers
        for (HttpField field : response.getHeaders()) {
            curi.putHttpResponseHeader(field.getName(), field.getValue());
        }

        // HTTP version annotations (for crawl log and WARC-Protocol)
        if (response.getVersion().equals(HttpVersion.HTTP_2)) {
            curi.getAnnotations().add("h2");
        } else if (response.getVersion().equals(HttpVersion.HTTP_3)) {
            curi.getAnnotations().add("h3");
        }
    }

    /**
     * Prepares the Recorder before a fetch begins: enables content digesting and applies the
     * length, time and rate limits. Also records the fetch begin time on the CrawlURI.
     */
    public void beginRecording(CrawlURI curi, Recorder recorder) {
        if (digestAlgorithm != null) recorder.getRecordedInput().setDigest(digestAlgorithm);
        recorder.getRecordedInput().setLimits(getMaxLengthBytes(),
                1000L * (long) getTimeoutSeconds(), getMaxFetchKBSec());
        curi.setFetchBeginTime(System.currentTimeMillis());
    }

    /**
     * Updates the CrawlURI with details from the Recorder after it is closed.
     */
    public void updateCrawlURIOnCompletion(CrawlURI curi, Recorder recorder) {
        curi.setFetchCompletedTime(System.currentTimeMillis());
        if (digestAlgorithm != null) {
            curi.setContentDigest(digestAlgorithm, recorder.getRecordedInput().getDigestValue());
        }
        curi.setContentSize(recorder.getRecordedInput().getSize());
        // add contentSize to extraInfo so it's available to log in the crawl log
        curi.addExtraInfo("contentSize", recorder.getRecordedInput().getSize());
    }

    @Override
    public void start() {
        if (isRunning()) return;
        super.start();
        if (httpClient == null) {
            httpClient = createHttpClient(cookieStore);
        }
        try {
            httpClient.start();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        // start() adds a default gzip decoder, remove it so that the client doesn't decode gzip for us
        httpClient.getContentDecoderFactories().clear();

        // Remove default auth protocol handlers because they throw exceptions when:
        // - 401 or 407 response has more than 16,384 bytes of content
        // - 401 response is missing the WWW-Authenticate header
        // - 407 response is missing the Proxy-Authenticate header
        httpClient.getProtocolHandlers().remove(ProxyAuthenticationProtocolHandler.NAME);
        httpClient.getProtocolHandlers().remove(WWWAuthenticationProtocolHandler.NAME);
    }

    @Override
    public void stop() {
        if (!isRunning()) return;
        super.stop();
        try {
            httpClient.stop();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        httpClient = null;
        proxies.clear();
    }

    public UserAgentProvider getUserAgentProvider() {
        return (UserAgentProvider) kp.get("userAgentProvider");
    }

    @Autowired
    public void setUserAgentProvider(UserAgentProvider provider) {
        kp.put("userAgentProvider", provider);
    }

    /**
     * If the fetch is not completed in this number of seconds, give up. Connections that stop
     * sending data are dropped sooner.
     */
    public void setTimeoutSeconds(int timeout) {
        kp.put("timeoutSeconds", timeout);
    }
    public int getTimeoutSeconds() {
        return (int) kp.get("timeoutSeconds");
    }
    {
        setTimeoutSeconds(1200); // 20 minutes
    }

    public void setDigestAlgorithm(String digestAlgorithm) {
        this.digestAlgorithm = digestAlgorithm;
    }

    public String getDigestAlgorithm() {
        return digestAlgorithm;
    }

    /**
     * Indicates whether the HTTP/2 protocol is enabled.
     */
    public boolean getUseHTTP2() {
        return useHTTP2;
    }

    /**
     * Configures whether the HTTP/2 protocol is enabled.
     */
    public void setUseHTTP2(boolean useHTTP2) {
        this.useHTTP2 = useHTTP2;
    }

    /**
     * Indicates whether the HTTP/3 protocol is enabled.
     */
    public boolean getUseHTTP3() {
        return useHTTP3;
    }

    /**
     * Configures whether HTTP/3 protocol should be enabled. Currently experimental and not enabled by default.
     */
    public void setUseHTTP3(boolean useHTTP3) {
        this.useHTTP3 = useHTTP3;
    }

    public TrustLevel getSslTrustLevel() {
        return sslTrustLevel;
    }

    /**
     * SSL certificate trust level. Range is from the default 'open' (trust all certs including
     * expired, selfsigned, and those for which we do not have a CA) through 'loose' (trust all
     * valid certificates including selfsigned), 'normal' (all valid certificates not including
     * selfsigned) to 'strict' (cert is valid and must match the server's hostname). With HTTP/3
     * certificates are checked unless the level is 'open'. Takes effect when the crawl starts.
     */
    public void setSslTrustLevel(TrustLevel sslTrustLevel) {
        this.sslTrustLevel = sslTrustLevel;
    }

    {
        setMaxLengthBytes(0L); // no limit
    }
    public long getMaxLengthBytes() {
        return (Long) kp.get("maxLengthBytes");
    }
    /**
     * Maximum length in bytes to fetch. Fetch is truncated at this length. A
     * value of 0 means no limit.
     */
    public void setMaxLengthBytes(long timeout) {
        kp.put("maxLengthBytes",timeout);
    }

    {
        setMaxFetchKBSec(0); // no limit
    }
    public int getMaxFetchKBSec() {
        return (Integer) kp.get("maxFetchKBSec");
    }
    /**
     * The maximum KB/sec to use when fetching data from a server. The default
     * of 0 means no maximum.
     */
    public void setMaxFetchKBSec(int rate) {
        kp.put("maxFetchKBSec",rate);
    }

    public HttpClient getHttpClient() {
        return httpClient;
    }

    private record CookieAdaptor(Cookie cookie) implements HttpCookie {
        @Override
        public String getName() {
            return cookie.getName();
        }

        @Override
        public String getValue() {
            return cookie.getValue();
        }

        @Override
        public int getVersion() {
            return cookie.getVersion();
        }

        @Override
        public Map<String, String> getAttributes() {
            return Map.of();
        }

        @Override
        public Instant getExpires() {
            return cookie.getExpiryDate().toInstant();
        }

        @Override
        public long getMaxAge() {
            return -1;
        }

        @Override
        public String getComment() {
            return cookie.getComment();
        }

        @Override
        public String getDomain() {
            return cookie.getDomain();
        }

        @Override
        public String getPath() {
            return cookie.getPath();
        }

        @Override
        public boolean isSecure() {
            return cookie.isSecure();
        }
    }

    private record CookieStoreAdaptor(AbstractCookieStore cookieStore) implements HttpCookieStore {
        @Override
        public boolean add(URI uri, HttpCookie cookie) {
            var basicCookie = new BasicClientCookie(cookie.getName(), cookie.getValue());
            basicCookie.setDomain(cookie.getDomain());
            basicCookie.setPath(cookie.getPath());
            basicCookie.setVersion(cookie.getVersion());
            basicCookie.setComment(cookie.getComment());
            if (cookie.getExpires() != null) {
                basicCookie.setExpiryDate(Date.from(cookie.getExpires()));
            }
            if (cookie.getMaxAge() >= 0) {
                basicCookie.setExpiryDate(new Date(System.currentTimeMillis() + cookie.getMaxAge() * 1000));
            }
            basicCookie.setSecure(cookie.isSecure());
            cookieStore.addCookie(basicCookie);
            return true;
        }

        @Override
        public List<HttpCookie> all() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<HttpCookie> match(URI uri) {
            String host = uri.getHost();
            if (host == null) host = uri.getAuthority(); // workaround for hosts containing underscores
            CookieStore hostCookieStore = cookieStore.cookieStoreFor(host);
            if (hostCookieStore == null) return Collections.emptyList();
            return hostCookieStore.getCookies().stream()
                    .map(c -> (HttpCookie) new CookieAdaptor(c)).toList();
        }

        @Override
        public boolean remove(URI uri, HttpCookie cookie) {
            return false;
        }

        @Override
        public boolean clear() {
            return false;
        }
    }

    /**
     * This is a workaround for HttpClientTransportDynamic always using the first protocol when ALPN is not supported.
     * We want to list HTTP/2 first, so it's preferred during negotiation, but if the server doesn't support ALPN, we
     * want to fall back to HTTP/1.1.
     */
    private static class HttpClientTransportHttp11Fallback extends HttpClientTransportDynamic {
        public HttpClientTransportHttp11Fallback(ClientConnector connector, ClientConnectionFactory.Info... infos) {
            super(connector, infos);
        }

        @Override
        public Connection newConnection(EndPoint endPoint, Map<String, Object> context) throws IOException {
            if (endPoint.getConnection() instanceof ALPNClientConnection alpn && alpn.getProtocol() == null) {
                // ALPN not supported
                return HttpClientConnectionFactory.HTTP11.getClientConnectionFactory()
                        .newConnection(endPoint, context);
            }
            return super.newConnection(endPoint, context);
        }
    }
}
