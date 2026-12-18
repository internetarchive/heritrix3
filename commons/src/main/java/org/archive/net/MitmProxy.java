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

package org.archive.net;

import org.archive.util.KeyTool;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.HttpProxy;
import org.eclipse.jetty.client.ProxyConfiguration;
import org.eclipse.jetty.http.ByteRange;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpURI;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.io.EndPoint;
import org.eclipse.jetty.proxy.ProxyHandler;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.server.handler.ConnectHandler;
import org.eclipse.jetty.server.handler.InetAccessHandler;
import org.eclipse.jetty.util.Callback;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.eclipse.jetty.http.HttpHeader.ACCEPT_ENCODING;

/**
 * An HTTP proxy server which intercepts TLS and records or replays responses.
 */
public class MitmProxy {
    private static final System.Logger logger = System.getLogger(MitmProxy.class.getName());
    /**
     * Jetty's default limit of 16 KiB is too small for some sites, mostly because of large
     * Content-Security-Policy headers. Jetty still starts with an 8 KiB buffer and only uses a
     * larger one for responses that need it.
     */
    static final int MAX_RESPONSE_HEADER_SIZE = 64 * 1024;
    private static final String UPSTREAM_PROXY = MitmProxy.class.getName() + ".upstreamProxy";
    private static final String SERVE_REQUESTED_RANGE =
            MitmProxy.class.getName() + ".serveRequestedRange";
    private final SslConnectionFactory sslConnectionFactory = new SslConnectionFactory();
    private final Server server;
    private final InetSocketAddress address;
    private ServerConnector loopbackConnector;
    private final InetAccessHandler accessHandler = new InetAccessHandler();
    private final RequestHandler requestHandler;

    /**
     * Creates a proxy that listens on a free port on 127.0.0.1 and accepts requests only from this machine.
     */
    public MitmProxy(RequestHandler requestHandler, String keystorePath) {
        this(requestHandler, keystorePath, "127.0.0.1", 0, List.of());
    }

    /**
     * Creates a proxy that listens on the given address and port as well as loopback, and accepts requests from
     * loopback and the allowed addresses.
     *
     * @param host the address to listen on
     * @param port the port to listen on, or 0 for any free port
     * @param allowedAddresses addresses that may use the proxy besides loopback, as patterns accepted by Jetty's
     *                         {@link org.eclipse.jetty.util.InetAddressPattern}. Requests from elsewhere get 403.
     */
    public MitmProxy(RequestHandler requestHandler, String keystorePath, String host, int port,
                     Collection<String> allowedAddresses) {
        this.requestHandler = requestHandler;
        address = new InetSocketAddress(host, port);
        server = new Server();
        ServerConnector connector = newConnector();
        connector.setHost(host);
        connector.setPort(port);
        server.addConnector(connector);
        accessHandler.include("127.0.0.0/8", "::1");
        allowedAddresses.forEach(accessHandler::include);
        generateKeystore(keystorePath);
        sslConnectionFactory.getSslContextFactory().setKeyStorePath(keystorePath);
        sslConnectionFactory.getSslContextFactory().setKeyStorePassword("password");
    }

    private ServerConnector newConnector() {
        var httpConfiguration = new HttpConfiguration();
        httpConfiguration.setMaxResponseHeaderSize(MAX_RESPONSE_HEADER_SIZE);
        return new ServerConnector(server, new HttpConnectionFactory(httpConfiguration));
    }

    private void generateKeystore(String keystorePath) {
        File keystoreFile = new File(keystorePath);
        if(!keystoreFile.exists())  {
            String[] args = {
                    "-keystore", keystorePath,
                    "-storepass", "password",
                    "-keypass", "password",
                    "-alias", "adhoc",
                    "-genkey", "-keyalg", "RSA",
                    "-dname", "CN=Heritrix Recording Proxy Certificate",
                    "-validity", "3650"};
            KeyTool.main(args);
        }
    }

    public int getPort() {
        try {
            return ((InetSocketAddress) ((ServerSocketChannel) server.getConnectors()[0].getTransport())
                    .getLocalAddress()).getPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void start() throws Exception {
        sslConnectionFactory.start();
        accessHandler.setHandler(new Handler.Sequence(
                new SslConnectHandler(),
                new MitmProxyHandler()));
        server.setHandler(accessHandler);
        server.start();
        if (!address.getAddress().isLoopbackAddress() && !address.getAddress().isAnyLocalAddress()) {
            loopbackConnector = newConnector();
            loopbackConnector.setHost(InetAddress.getLoopbackAddress().getHostAddress());
            loopbackConnector.setPort(getPort());
            server.addConnector(loopbackConnector);
            loopbackConnector.start();
        }
    }

    public void stop() throws Exception {
        server.stop();
        if (loopbackConnector != null) {
            server.removeConnector(loopbackConnector);
            loopbackConnector = null;
        }
        sslConnectionFactory.stop();
    }

    public record Request(org.eclipse.jetty.server.Request request, Response response, Callback callback) {
        public String url() {
            return request().getHttpURI().asString();
        }

        public void setListener(ExchangeListener listener) {
            request.setAttribute(ExchangeListener.class.getName(), listener);
        }

        public void sendResponse(int status, Map<String,String> headers, InputStream body) throws IOException {
            HttpFields.Mutable fields = HttpFields.build();
            headers.forEach(fields::put);
            sendResponse(status, fields, body);
        }

        public void sendResponse(int status, HttpFields headers, InputStream body)
                throws IOException {
            response.setStatus(status);
            response.getHeaders().add(headers);
            body.transferTo(Content.Sink.asOutputStream(response));
            callback().succeeded();
        }

        public void setUpstreamProxy(ProxyConfiguration.Proxy proxy) {
            request.setAttribute(UPSTREAM_PROXY, proxy);
        }

        /**
         * Sends the client only the single range its Range header asks for, as a 206 Partial
         * Content, if the upstream response is a 200 with a Content-Length and no
         * Content-Encoding that the client's If-Range header, if any, matches. Otherwise sends
         * the whole response. The upstream request should be made without the Range and If-Range
         * headers.
         */
        public void serveRequestedRange() {
            request.setAttribute(SERVE_REQUESTED_RANGE, true);
        }
    }

    /**
     * Whether an If-Range header allows a range to be served from a representation with the given
     * validators. An absent If-Range always does.
     */
    public static boolean ifRangeMatches(String ifRange, String etag, String lastModified) {
        if (ifRange == null) return true;
        if (ifRange.startsWith("\"")) return ifRange.equals(etag);
        if (ifRange.startsWith("W/")) return false;
        return ifRange.equals(lastModified);
    }

    public interface RequestHandler {
        /**
         * Handles a request to the proxy server. Must either:
         * <ul>
         *     <li>write an immediate response, in which case the proxy won't make an upstream request
         *     <li>return an {@link ExchangeListener} to record the exchange with the upstream server
         *     <li>return null to let the proxy make an upstream request without recording it
         * </ul>
         */
        void handle(Request request) throws IOException;
    }

    public interface ExchangeListener extends
            org.eclipse.jetty.client.Request.BeginListener,
            org.eclipse.jetty.client.Request.HeadersListener,
            org.eclipse.jetty.client.Request.ContentListener,
            org.eclipse.jetty.client.Response.ContentListener,
            org.eclipse.jetty.client.Response.HeadersListener,
            org.eclipse.jetty.client.Response.CompleteListener {
    }

    private class MitmProxyHandler extends ProxyHandler.Forward {
        @Override
        protected HttpClient newHttpClient() {
            HttpClient httpClient = super.newHttpClient();
            httpClient.setMaxConnectionsPerDestination(6);
            httpClient.setFollowRedirects(false);
            httpClient.setUserAgentField(null);
            return httpClient;
        }

        @Override
        public boolean handle(org.eclipse.jetty.server.Request request, Response response, Callback callback) {
            try {
                requestHandler.handle(new Request(request, response, callback));
                if (response.isCommitted()) return true;
                return super.handle(request, response, callback);
            } catch (Throwable t) {
                logger.log(System.Logger.Level.WARNING, "Error handling proxy request for "
                        + request.getHttpURI() + ": " + t, t);
                callback.failed(t);
                return true;
            }
        }

        @Override
        protected HttpURI rewriteHttpURI(org.eclipse.jetty.server.Request clientToProxyRequest) {
            var uri = HttpURI.build(super.rewriteHttpURI(clientToProxyRequest));
            // HttpClient uses java.net.URI which is stricter about percent encoding than browsers
            if (uri.getPath() != null) uri.path(percentEncode(uri.getPath(), JAVA_URI_PATH_CHARS));
            if (uri.getQuery() != null) uri.query(percentEncode(uri.getQuery(), JAVA_URI_QUERY_CHARS));
            return uri;
        }

        private static final boolean[] JAVA_URI_PATH_CHARS = new boolean[128];
        private static final boolean[] JAVA_URI_QUERY_CHARS;

        static {
            // slash and @
            JAVA_URI_PATH_CHARS['/'] = true; JAVA_URI_PATH_CHARS['@'] = true;
            // alphanum
            for (char c = '0'; c <= '9'; c++) JAVA_URI_PATH_CHARS[c] = true;
            for (char c = 'A'; c <= 'Z'; c++) JAVA_URI_PATH_CHARS[c] = true;
            for (char c = 'a'; c <= 'z'; c++) JAVA_URI_PATH_CHARS[c] = true;
            // unreserved
            for (char c : "_-!.~'()*".toCharArray()) JAVA_URI_PATH_CHARS[c] = true;
            // punct
            for (char c : ",;:$&+=".toCharArray()) JAVA_URI_PATH_CHARS[c] = true;

            JAVA_URI_QUERY_CHARS = Arrays.copyOf(JAVA_URI_PATH_CHARS, 128);
            JAVA_URI_QUERY_CHARS['?'] = true;
        }

        private static String percentEncode(String s, boolean[] chars) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder(bytes.length);
            for (byte b : bytes) {
                if ((b & 0xff) < 128 && chars[b & 0xff]) {
                    sb.append((char)b);
                } else {
                    sb.append('%');
                    sb.append(upperHexDigit((b >> 4) & 0xf));
                    sb.append(upperHexDigit(b & 0xf));
                }
            }
            return sb.toString();
        }

        private static char upperHexDigit(int n) {
            return (char) ((n < 10 ? '0' : 'A' - 10) + n);
        }

        @Override
        protected org.eclipse.jetty.client.Request.Content newProxyToServerRequestContent(
                org.eclipse.jetty.server.Request clientToProxyRequest,
                Response proxyToClientResponse,
                org.eclipse.jetty.client.Request proxyToServerRequest) {
            var listener = (ExchangeListener)clientToProxyRequest.getAttribute(ExchangeListener.class.getName());
            if (listener != null) {
                return new RecordingProxyRequestContent(clientToProxyRequest, proxyToServerRequest, listener);
            }
            return super.newProxyToServerRequestContent(clientToProxyRequest, proxyToClientResponse, proxyToServerRequest);
        }

        @Override
        protected void addProxyHeaders(org.eclipse.jetty.server.Request clientToProxyRequest, org.eclipse.jetty.client.Request proxyToServerRequest) {
            proxyToServerRequest.headers(headers -> {
                // Ensure we only get the encodings we support
                headers.put(ACCEPT_ENCODING, "gzip");

                // Host header is not allowed in HTTP/2
                headers.remove(HttpHeader.HOST);
            });

            ProxyConfiguration.Proxy upstreamProxy = (HttpProxy)clientToProxyRequest.getAttribute(UPSTREAM_PROXY);
            if (upstreamProxy != null) {
                addUpstreamProxyIfAbsent(upstreamProxy);
                proxyToServerRequest.tag(upstreamProxy);
            }

            var listener = (ExchangeListener)clientToProxyRequest.getAttribute(ExchangeListener.class.getName());
            if (listener != null) {
                proxyToServerRequest.onRequestBegin(listener);
                proxyToServerRequest.onRequestHeaders(listener);
                // Note: We don't use proxyToServerRequest.onRequestContent(listener)
                // because it's quirky and the buffer it passes doesn't have the limit
                // set and includes browser-to-proxy bytes not proxy-to-server. So we
                // use RecordingProxyRequestContent to tap the request body instead.
                proxyToServerRequest.onResponseHeaders(listener);
                proxyToServerRequest.onResponseContent(listener);
                proxyToServerRequest.onComplete(listener);
            }
        }

        @Override
        protected org.eclipse.jetty.client.Response.CompleteListener newServerToProxyResponseListener(
                org.eclipse.jetty.server.Request clientToProxyRequest,
                org.eclipse.jetty.client.Request proxyToServerRequest,
                Response proxyToClientResponse, Callback proxyToClientCallback) {
            if (clientToProxyRequest.getAttribute(SERVE_REQUESTED_RANGE) != null) {
                return new RangeResponseListener(clientToProxyRequest, proxyToServerRequest,
                        proxyToClientResponse, proxyToClientCallback);
            }
            return super.newServerToProxyResponseListener(clientToProxyRequest,
                    proxyToServerRequest, proxyToClientResponse, proxyToClientCallback);
        }

        private void addUpstreamProxyIfAbsent(ProxyConfiguration.Proxy proxy) {
            for (var existingProxy : getHttpClient().getProxyConfiguration().getProxies()) {
                if (existingProxy == proxy) return;
            }
            getHttpClient().getProxyConfiguration().addProxy(proxy);
        }

        /**
         * Forwards only a range of the response body to the client.
         */
        private class RangeResponseListener extends ProxyResponseListener {
            private final List<String> rangeHeaders;
            private final String ifRange;
            private final Response proxyToClientResponse;
            private ByteRange range;
            private long position;

            RangeResponseListener(org.eclipse.jetty.server.Request clientToProxyRequest,
                                  org.eclipse.jetty.client.Request proxyToServerRequest,
                                  Response proxyToClientResponse, Callback proxyToClientCallback) {
                super(clientToProxyRequest, proxyToServerRequest, proxyToClientResponse,
                        proxyToClientCallback);
                this.rangeHeaders =
                        clientToProxyRequest.getHeaders().getValuesList(HttpHeader.RANGE);
                this.ifRange = clientToProxyRequest.getHeaders().get(HttpHeader.IF_RANGE);
                this.proxyToClientResponse = proxyToClientResponse;
            }

            @Override
            public void onHeaders(org.eclipse.jetty.client.Response serverToProxyResponse) {
                super.onHeaders(serverToProxyResponse);
                HttpFields headers = serverToProxyResponse.getHeaders();
                long length = headers.getLongField(HttpHeader.CONTENT_LENGTH);
                if (serverToProxyResponse.getStatus() != 200 || length < 0
                        || headers.contains(HttpHeader.CONTENT_ENCODING)
                        || !ifRangeMatches(ifRange, headers.get(HttpHeader.ETAG),
                                headers.get(HttpHeader.LAST_MODIFIED))) {
                    return;
                }
                List<ByteRange> ranges = ByteRange.parse(rangeHeaders, length);
                if (ranges.size() != 1) return;
                range = ranges.get(0);
                proxyToClientResponse.setStatus(206);
                proxyToClientResponse.getHeaders()
                        .put(HttpHeader.CONTENT_RANGE, range.toHeaderValue(length))
                        .put(HttpHeader.CONTENT_LENGTH, range.getLength());
            }

            @Override
            public void onContent(org.eclipse.jetty.client.Response serverToProxyResponse,
                                  Content.Chunk chunk, Runnable demander) {
                if (range == null) {
                    super.onContent(serverToProxyResponse, chunk, demander);
                    return;
                }
                ByteBuffer buffer = chunk.getByteBuffer();
                long chunkStart = position;
                position += buffer.remaining();
                long from = Math.max(range.first(), chunkStart);
                long to = Math.min(range.last() + 1, position);
                if (from >= to) {
                    demander.run();
                    return;
                }
                ByteBuffer slice = buffer.slice(buffer.position() + (int) (from - chunkStart),
                        (int) (to - from));
                super.onContent(serverToProxyResponse, Content.Chunk.asChunk(slice, false, chunk),
                        demander);
            }
        }

        private class RecordingProxyRequestContent extends ProxyRequestContent {
            private final org.eclipse.jetty.client.Request proxyToServerRequest;
            private final ExchangeListener listener;

            public RecordingProxyRequestContent(org.eclipse.jetty.server.Request clientToProxyRequest,
                                                org.eclipse.jetty.client.Request proxyToServerRequest,
                                                ExchangeListener listener) {
                super(clientToProxyRequest);
                this.proxyToServerRequest = proxyToServerRequest;
                this.listener = listener;
            }

            @Override
            public Content.Chunk read() {
                Content.Chunk chunk = super.read();
                if (chunk != null && !Content.Chunk.isFailure(chunk) && chunk.hasRemaining()) {
                    listener.onContent(proxyToServerRequest, chunk.getByteBuffer().asReadOnlyBuffer());
                }
                return chunk;
            }
        }
    }

    /**
     * Handles the CONNECT method by upgrading the connection to SSL.
     */
    private class SslConnectHandler extends ConnectHandler {
        @Override
        protected void handleConnect(org.eclipse.jetty.server.Request request, Response response, Callback callback, String serverAddress) {
            EndPoint clientEP = request.getTunnelSupport().getEndPoint();
            var sslConnection = sslConnectionFactory.newConnection(server.getConnectors()[0], clientEP);
            request.setAttribute(HttpStream.UPGRADE_CONNECTION_ATTRIBUTE, sslConnection);
            response.setStatus(200);
            callback.succeeded();
        }
    }
}
