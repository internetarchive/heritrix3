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
package org.archive.modules.extractor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.archive.modules.CrawlURI;
import org.archive.net.UURI;
import org.archive.net.UURIFactory;
import org.archive.util.Recorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit test for {@link ExtractorJS}.
 *
 * @author gojomo
 * @author nlevitt
 */
public class ExtractorJSTest extends StringExtractorTestBase {

    static Stream<Arguments> unicodeEscapeUrls() {
        return Stream.of(
                Arguments.of("\\u{61}.html", "a.html"),
                Arguments.of("\\u{79F}.html", "\u079f.html"),
                Arguments.of("\\u{1f600}.html", "\ud83d\ude00.html"),
                Arguments.of("\\u{000000000061}.html", "a.html"),
                Arguments.of("\\u{61}\\u002f\\u{62}.html", "a/b.html"),
                Arguments.of("\\u0061.html", "a.html"));
    }

    @ParameterizedTest
    @MethodSource("unicodeEscapeUrls")
    void extractsUnicodeEscapeUrls(String escaped, String decoded) throws Exception {
        for (TestData data : makeData("var url = 'http://example.com/" + escaped + "';",
                "http://example.com/" + decoded)) {
            data.uri.setFetchStatus(200);
            extractor.process(data.uri);
            assertEquals(Set.of(data.expectedResult), data.uri.getOutLinks());
            assertNoSideEffects(data.uri);
        }
    }

    static Stream<Arguments> escapedBackslashes() {
        return Stream.of(
                Arguments.of("\\\\u{61}", "\\u{61}"),
                Arguments.of("\\\\\\u{61}", "\\a"),
                Arguments.of("\\u{5c}u{61}", "\\u{61}"),
                Arguments.of("\\u005cu{61}", "\\u{61}"),
                Arguments.of("\\u{0}", "\0"),
                Arguments.of("\\u{10FFFF}", "\udbff\udfff"),
                Arguments.of("\\u{D800}", "\ud800"));
    }

    @ParameterizedTest
    @MethodSource("escapedBackslashes")
    void preservesEscapeBoundaries(String escaped, String decoded) {
        assertEquals(decoded, ExtractorJS.UNESCAPE_JAVASCRIPT.translate(escaped));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\u{110000}", "\\u{ffffffffffffffff}"})
    void rejectsInvalidCodePointEscapes(String escaped) {
        assertThrows(IllegalArgumentException.class,
                () -> ExtractorJS.UNESCAPE_JAVASCRIPT.translate(escaped));
    }

    static Stream<Arguments> moduleRelativeUrls() {
        String dir = "http://example.com/themes/node_modules/@pf/pfe-modal/dist/";
        String parent = "http://example.com/themes/node_modules/@pf/";
        String via = "http://example.com/";
        return Stream.of(
                // static import, minified
                Arguments.of("import e from\"../../pfelement/dist/pfelement.min.js\";",
                        parent + "pfelement/dist/pfelement.min.js", LinkContext.JS_IMPORT, Hop.EMBED),
                // absolute and protocol-relative specifiers
                Arguments.of("import x from 'https://cdn.example.org/x.js';", "https://cdn.example.org/x.js", LinkContext.JS_IMPORT, Hop.EMBED),
                Arguments.of("import('//cdn.example.org/y.js')", "http://cdn.example.org/y.js", LinkContext.JS_IMPORT, Hop.EMBED),
                // side-effect import
                Arguments.of("}import\"./side.js\";", dir + "side.js", LinkContext.JS_IMPORT, Hop.EMBED),
                // re-export
                Arguments.of("export{default as c}from\"./reexport.js\"", dir + "reexport.js", LinkContext.JS_IMPORT, Hop.EMBED),
                // dynamic import
                Arguments.of("import (\n  './lazy.js')", dir + "lazy.js", LinkContext.JS_IMPORT, Hop.EMBED),
                Arguments.of("import('./data.json', {with: {type: 'json'}})", dir + "data.json", LinkContext.JS_IMPORT, Hop.EMBED),
                Arguments.of("import(`./es-oeIDeGIe.js`)", dir + "es-oeIDeGIe.js", LinkContext.JS_IMPORT, Hop.EMBED),
                // concatenated, so only a prefix: still resolved against the via
                Arguments.of("import('./locale/' + lang)", via + "locale/", LinkContext.JS_MISC, Hop.SPECULATIVE),
                // import.meta.resolve doesn't necessarily load it
                Arguments.of("import.meta.resolve('./resolved.js')", dir + "resolved.js", LinkContext.JS_MISC, Hop.SPECULATIVE),
                // new URL relative to the module
                Arguments.of("new URL('assets/logo.png', import.meta.url)", dir + "assets/logo.png", LinkContext.JS_MISC, Hop.SPECULATIVE),
                // not module specifiers: still resolved against the via
                Arguments.of("var u = './not-an-import.js';", via + "not-an-import.js", LinkContext.JS_MISC, Hop.SPECULATIVE),
                Arguments.of("var u = `./VideoPlayer-BQugCaKG.js`;", via + "VideoPlayer-BQugCaKG.js", LinkContext.JS_MISC, Hop.SPECULATIVE),
                Arguments.of("foo.import('./method.js')", via + "method.js", LinkContext.JS_MISC, Hop.SPECULATIVE),
                Arguments.of("var s = \"import(\\\"./quoted.js\\\")\";", via + "quoted.js", LinkContext.JS_MISC, Hop.SPECULATIVE),
                Arguments.of("new URL('./doc.js', document.baseURI)", via + "doc.js", LinkContext.JS_MISC, Hop.SPECULATIVE),
                Arguments.of("fetch('./data.json', import.meta.url)", via + "data.json", LinkContext.JS_MISC, Hop.SPECULATIVE));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "import x from 'lodash/fp.js';",
            "import('lodash/fp.js')",
            "import.meta.resolve('lodash/fp.js')"})
    void ignoresBareModuleSpecifiers(String content) throws Exception {
        UURI via = UURIFactory.getInstance("http://example.com/");
        UURI src = UURIFactory.getInstance("http://example.com/dist/app.js");
        CrawlURI curi = new CrawlURI(src, "E", via, LinkContext.EMBED_MISC);
        curi.setContentType("text/javascript");
        curi.setRecorder(createRecorder(content, "UTF-8"));
        curi.setContentSize(content.length());
        curi.setFetchStatus(200);

        extractor.process(curi);

        assertEquals(Set.of(), curi.getOutLinks());
    }

    @ParameterizedTest
    @MethodSource("moduleRelativeUrls")
    void resolvesModuleSpecifiersAgainstScriptUrl(String content, String expected,
            LinkContext expectedContext, Hop expectedHop) throws Exception {
        UURI via = UURIFactory.getInstance("http://example.com/");
        UURI src = UURIFactory.getInstance(
                "http://example.com/themes/node_modules/@pf/pfe-modal/dist/pfe-modal.min.js");
        CrawlURI curi = new CrawlURI(src, "E", via, LinkContext.EMBED_MISC);
        curi.setContentType("text/javascript");
        curi.setRecorder(createRecorder(content, "UTF-8"));
        curi.setContentSize(content.length());
        curi.setFetchStatus(200);

        extractor.process(curi);

        assertEquals(1, curi.getOutLinks().size());
        CrawlURI link = curi.getOutLinks().iterator().next();
        assertEquals(expected, link.getURI());
        assertEquals(expectedContext, link.getViaContext());
        assertEquals(expectedHop.getHopString(), link.getLastHop());
    }

    static Stream<Arguments> webpackRuntimes() {
        String chunks = "r.u=e=>\"static/chunks/\"+e+\".\"+{1:\"aa\"}[e]+\".js\","
                + "r.miniCssF=e=>\"static/css/bb.css\",";
        String auto = "(()=>{var e;if(!e)throw Error(\"Automatic publicPath is not supported in "
                + "this browser\");e=e.replace(/\\/[^\\/]+$/,\"/\"),r.p=e+\"../../\"})()";
        String site = "http://example.com/_next/";
        String cdn = "https://cdn.example.net/site/_next/";
        Set<String> siteChunks = Set.of(site + "static/chunks/1.aa.js", site + "static/css/bb.css");
        Set<String> cdnChunks = Set.of(cdn + "static/chunks/1.aa.js", cdn + "static/css/bb.css");
        return Stream.of(
                // the script is under its public path
                Arguments.of(chunks + "r.p=\"/_next/\"", site + "static/chunks/webpack-cc.js",
                        siteChunks, siteChunks),
                // set at run time to where the script is, so derived from the script's URL
                Arguments.of(chunks + "r.p=\"/_next/\"", cdn + "static/chunks/webpack-cc.js",
                        cdnChunks, siteChunks),
                // relative to whichever page loads the script
                Arguments.of(chunks + "r.p=\"assets/\"", site + "static/chunks/webpack-cc.js",
                        siteChunks, Set.of("http://example.com/shop/assets/static/chunks/1.aa.js",
                                "http://example.com/shop/assets/static/css/bb.css")),
                // can't be derived from the script's URL
                Arguments.of("r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",r.p=\"/js/\"",
                        "http://example.com/v1/app.js",
                        Set.of(), Set.of("http://example.com/js/1.aa.js")),
                // relative to the script, which an inline script doesn't have
                Arguments.of(chunks + auto, site + "static/chunks/webpack-cc.js",
                        siteChunks, Set.of()));
    }

    @ParameterizedTest
    @MethodSource("webpackRuntimes")
    void extractsWebpackChunks(String content, String script, Set<String> expected,
            Set<String> unused) throws Exception {
        assertEquals(expected, chunkLinks(processScript(script, content)));
    }

    @ParameterizedTest
    @MethodSource("webpackRuntimes")
    void extractsWebpackChunksFromInlineScripts(String content, String unusedScript,
            Set<String> unused, Set<String> expected) throws Exception {
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance("http://example.com/shop/"));

        ((ExtractorJS) extractor).considerStrings(extractor, curi, content);

        assertEquals(expected, chunkLinks(curi));
    }

    @Test
    void extractsNoChunksWithoutChunkFinders() throws Exception {
        ((ExtractorJS) extractor).setChunkFinders(List.of());
        CrawlURI curi = processScript("http://example.com/js/runtime.js",
                "r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",r.p=\"/js/\"");
        assertEquals(Set.of(), chunkLinks(curi));
    }

    @ParameterizedTest
    @CsvSource({
            "https://cdn.example.net/site/_next/static/chunks/0a.js, "
                    + "https://cdn.example.net/site/_next/static/chunks/1b.js "
                    + "https://cdn.example.net/site/_next/static/chunks/2c.css",
            // the chunk base path is unknown, so the paths aren't resolved against the page
            "http://example.com/js/app.js, ''"})
    void extractsTurbopackChunks(String script, String expected) throws Exception {
        assertOnlyChunkLinks(expected, processScript(script, "218971,e=>{e.v(t=>Promise.all(["
                + "\"static/chunks/1b.js\",\"static/chunks/2c.css\"].map(t=>e.l(t)))"
                + ".then(()=>t(576120)))}"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "https://cdn.example.net/site/assets/Page-0a.js | \"assets/Video-1b.js\",\"assets/"
                    + "Video-2c.css\" | https://cdn.example.net/site/assets/Video-1b.js "
                    + "https://cdn.example.net/site/assets/Video-2c.css",
            "https://example.com/_app/immutable/entry/app-0a.js | \"../nodes/1b.js\","
                    + "\"../assets/2c.css\" | https://example.com/_app/immutable/nodes/1b.js "
                    + "https://example.com/_app/immutable/assets/2c.css",
            // the base URL is unknown, so the paths aren't resolved against the page
            "http://example.com/js/app.js | \"assets/Video-1b.js\" | ''"})
    void extractsViteChunks(String script, String dependencies, String expected)
            throws Exception {
        assertOnlyChunkLinks(expected, processScript(script, "const __vite__mapDeps=(i,"
                + "m=__vite__mapDeps,d=(m.f||(m.f=[" + dependencies + "])))=>i.map(i=>d[i]);"));
    }

    private CrawlURI processScript(String script, String content) throws Exception {
        UURI via = UURIFactory.getInstance("http://example.com/products/");
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance(script), "E", via,
                LinkContext.EMBED_MISC);
        curi.setContentType("text/javascript");
        curi.setRecorder(createRecorder(content, "UTF-8"));
        curi.setContentSize(content.length());
        curi.setFetchStatus(200);
        extractor.process(curi);
        return curi;
    }

    private static void assertOnlyChunkLinks(String expected, CrawlURI curi) {
        assertEquals(expected.isEmpty() ? Set.of() : Set.of(expected.split(" ")),
                chunkLinks(curi));
        assertEquals(chunkLinks(curi).size(), curi.getOutLinks().size());
    }

    private static Set<String> chunkLinks(CrawlURI curi) {
        Set<String> chunks = new HashSet<>();
        for (CrawlURI link : curi.getOutLinks()) {
            if (link.getLastHop().equals(Hop.EMBED.getHopString())) {
                assertEquals(link.getURI().endsWith(".css") ? LinkContext.EMBED_MISC
                        : LinkContext.JS_IMPORT, link.getViaContext());
                chunks.add(link.getURI());
            }
        }
        return chunks;
    }

    final public static String[] VALID_TEST_DATA = new String[] {
        "var foo = \"http://www.example.com/outlink\";",
        "http://www.example.com/outlink",

        "var foo = `http://www.example.com/outlink`;",
        "http://www.example.com/outlink",

        "import(`https://cdn.example.com/${version}/app.js`)",
        null,

        "var u = `https://example.com/assets/${name}.png`;",
        null,
        
        "var foo = \"<a href=\\\"http://www.example.com/outlink\\\">link in html in string</a>\";",
        "http://www.example.com/outlink",
        
        "var foo = \"<a href=\\\"http:\\/\\/www.example.com\\/outlink\\\">link in html in string with gratuitous escaping</a>\";",
        "http://www.example.com/outlink",

        "'string with spaces','http://example.com/outlink'",
        "http://example.com/outlink",
        
        "'string_with_\\'nested/quoted/relative/url.html\\'_inside_of_it'",
        "http://www.archive.org/foo/nested/quoted/relative/url.html",
        
        "scheme-less_\\\\\\'example.org/outlink\\\\\\'_with_extra_escaping on the quotes",
        "http://example.org/outlink",
        
        "var h1=Math.max.apply(null, $('.ro1 div.box').map(function(){return $(this).height()}).get());",
        null, // no outlinks
        
        "if(window.archive_analytics) { window.archive_analytics.values['server_ms'] = 114; window.archive_analytics.values['server_name'] = \"www26.us.archive.org\"};",
        "http://www26.us.archive.org/",
        
        "\"layoutAction\" : \"https:\\/\\/example.com\\/rest\\/dashboards\\/1.0\\/10000\\/layout\"",
        "https://example.com/rest/dashboards/1.0/10000/layout",
        
        "ga.src = ('https:' == document.location.protocol ? 'https://ssl' : 'http://www",
        null, // expect absolute urls to have dots in the authority (sorry ipv6)
        
        "_gaq.push(['_setDomainName', '.example.com']);",
        null,
        
        "_gaq.push(['_setDomainName', 'example.com']);",
        "http://example.com/",
        
        "document.write(unescape(\"%3Cscript src='\" + cdJsHost + \"j.example.com/cr.js' type='text/javascript'%3E%3C/script%3E\"));",
        null,
        
        "scr.src = host + \"/j/roundtrip.js\";",
        "http://www.archive.org/j/roundtrip.js",

        "c+'\" width=\"'+b+'\" border=\"0\" src=\"'+a+'\" />'};return 0==a.example_conversion_format&&a.example_conversion_domain==f?'<a href=\"'+(r(b)+\"//services.example.com/sitestats/\"+({ar:1,bg:1,cs:1,da:1,de:1,el:1,en_AU:1,en_US:1,en_GB:1,es:1,",
        "http://services.example.com/sitestats/", // :-\
        
        "_CN:1,zh_TW:1}[a.example_conversion_language]?a.example_conversion_language+\".html\":\"en_US.html\")+\"?cid=\"+i(a.example_conversion_id))+",
        "http://www.archive.org/foo/en_US.html",
        
        "var blah='/question/mark/but/no/query/string.html?';",
        null,

        "var blah='/query/string/without/equals.html?foo';",
        null,

        "var blah='/query/string/without/value.html?foo=';",
        "http://www.archive.org/query/string/without/value.html?foo=",

        "var blah='/query/string/without/double/equals.html?foo==bar';",
        null,

        "var blah='/good/query/string.html?foo=bar';",
        "http://www.archive.org/good/query/string.html?foo=bar",
        
        "var blah='/good/query/string.html?foo=bar#with-good-hash-fragment';",
        "http://www.archive.org/good/query/string.html?foo=bar",
        
        "var blah='/good/query/string.html?foo=bar#with!bad!hash-fragment';",
        null,
        
        "var blah='/bad!/path/segment.html?foo=bar';",
        null,

        "var blah='/good/query/value/with/url-escaping.html?foo=bar%20bar';",
        "http://www.archive.org/good/query/value/with/url-escaping.html?foo=bar%20bar",
        
        "var blah='/good/query/value/with/url-escaping.html?foo=bar%20bar';",
        "http://www.archive.org/good/query/value/with/url-escaping.html?foo=bar%20bar",

        "\\u0027project_detail.aspx?guid=unicodesinglequote\\u0027",
        "http://www.archive.org/foo/project_detail.aspx?guid=unicodesinglequote",

        "\\u0022project_detail.aspx?guid=unicodedoublequote\\u0022",
        "http://www.archive.org/foo/project_detail.aspx?guid=unicodedoublequote",

        "{url: '/static/0000/2683/good_filename_with.two_dots.jpg',caption:'blah blah' }",
        "http://www.archive.org/static/0000/2683/good_filename_with.two_dots.jpg",

        "{nonUrl: 'non-filename.with_two.dots',etc:'foo foo' }",
        null,

        "\"FileRef\": \"\\u002fsites\\u002fprb\\u002fPublic Comment Emails PDF\\u002fOpen Records Law_1r71vq4i.pdf\",\"",
        "http://www.archive.org/sites/prb/Public Comment Emails PDF/Open Records Law_1r71vq4i.pdf",

        "\"FileRef\": \"\\u002fsites\\u002fprb\\u002fPublic Comment Emails PDF\\u002fOpen Records Law_1r71vq4i.bad\",\"",
        null,

        "\"FileRef\": \"\\u002fsites\\u002fprb\\u002fPublic Comment Emails PDF\\u002fOpenRecordsLaw_1r71vq4i.bad\",\"",
        null,

        "\"FileRef\": \"\\u002fsites\\u002fprb\\u002fPublic Comment Emails PDF\\u002fOpen Records Law_1r71vq4i\",\"",
        null,

        "\"FileRef\": \"\\u002fsites\\u002fprb\\u002fPublic Comment Emails PDF\\u002fOpenRecordsLaw_1r71vq4i\",\"",
        null,

        /*
         * XXX this one fails currently because the string has no slashes or
         * dots, until it is javascript-unescaped, which happens too late.
         * Unescaping earlier involves converting many more CharSubSequence to
         * String. Is it worth the performance hit?
         */
        // "\"FileRef\": \"\\u002fsites\\u002fprb\\u002fPublicCommentEmailsPDF\\u002fOpenRecordsLaw_1r71vq4i\",\"",
        // "http://www.archive.org/sites/prb/PublicCommentEmailsPDF/OpenRecordsLaw_1r71vq4i",
    };

    @Override
    protected String[] getValidTestData() {
        return VALID_TEST_DATA;
    }
    
    @Override
    protected Extractor makeExtractor() {
        ExtractorJS result = new ExtractorJS();
        UriErrorLoggerModule ulm = new UnitTestUriLoggerModule();  
        result.setLoggerModule(ulm);
        return result;
    }
    
    @Override
    protected Collection<TestData> makeData(String content, String destURI)
    throws Exception {
        List<TestData> result = new ArrayList<TestData>();
        UURI src = UURIFactory.getInstance("http://www.archive.org/foo/dummy.js");
        CrawlURI euri = new CrawlURI(src, null, src, LinkContext.NAVLINK_MISC);
        Recorder recorder = createRecorder(content, "UTF-8");
        euri.setContentType("text/javascript");
        euri.setRecorder(recorder);
        euri.setContentSize(content.length());

        if (destURI != null) {
            UURI dest = UURIFactory.getInstance(destURI);
            CrawlURI link = euri.createCrawlURI(dest, LinkContext.JS_MISC, Hop.SPECULATIVE);
            result.add(new TestData(euri, link));
        } else {
            result.add(new TestData(euri, null));
        }
        
        return result;
    }
}
