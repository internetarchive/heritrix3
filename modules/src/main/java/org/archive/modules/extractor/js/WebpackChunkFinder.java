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
package org.archive.modules.extractor.js;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the chunk files that a webpack or Rspack runtime can load, by
 * evaluating the runtime's chunk filename functions for each chunk id they
 * mention. Only the expressions webpack generates for these functions are
 * understood, such as
 * {@code e=>"static/"+({1:"name"}[e]||e)+"."+{1:"hash",2:"hash"}[e]+".js"}.
 */
public final class WebpackChunkFinder implements ChunkFinder {

    // __webpack_require__.u (scripts), .miniCssF (stylesheets from mini-css-extract-plugin)
    // and .k (stylesheets from webpack's own CSS support). The runtime's name before the dot
    // is read by runtimeName(), since starting the pattern with it makes searching slow.
    private static final Pattern FILENAME_FUNCTION =
            Pattern.compile("\\.(?:u|miniCssF|k)=(?![=>])");

    // __webpack_require__.p
    private static final Pattern PUBLIC_PATH = Pattern.compile("\\.p=(?!=)");

    private static final String AUTO_PUBLIC_PATH_ERROR =
            "Automatic publicPath is not supported in this browser";

    // .replace(/regex/flags,"string")
    private static final Pattern REPLACE_CALL = Pattern.compile("\\.replace\\(/"
            + "(?:\\[(?:[^\\]\\\\\\n]|\\\\.)*]|\\\\.|[^/\\\\\\[\\n])+" // regex body
            + "/[a-z]*,\"[^\"\\\\\\n]*\"\\)");

    // how far back from an automatic public path assignment to look for its error message
    private static final int AUTO_PUBLIC_PATH_LOOKBEHIND = 300;

    private static final int MAX_DEPTH = 500;

    // the most evaluation steps for one filename function, across all its chunk ids
    private static final int MAX_STEPS = 20_000_000;

    @Override
    public List<ChunkPaths> find(CharSequence script) {
        Map<String, Set<String>> filenamesByRuntime = new LinkedHashMap<>();
        Matcher matcher = FILENAME_FUNCTION.matcher(script);
        while (matcher.find()) {
            String runtime = runtimeName(script, matcher.start());
            if (runtime == null) {
                continue;
            }
            Set<String> filenames = new Parser(script, matcher.end()).filenames();
            if (!filenames.isEmpty()) {
                filenamesByRuntime.computeIfAbsent(runtime, k -> new LinkedHashSet<>())
                        .addAll(filenames);
            }
        }
        if (filenamesByRuntime.isEmpty()) {
            return List.of();
        }

        Map<String, List<PublicPath>> publicPaths = new HashMap<>();
        matcher = PUBLIC_PATH.matcher(script);
        while (matcher.find()) {
            String runtime = runtimeName(script, matcher.start());
            if (runtime != null && filenamesByRuntime.containsKey(runtime)) {
                publicPaths.computeIfAbsent(runtime, k -> new ArrayList<>())
                        .add(publicPath(script, matcher.start() - runtime.length(), matcher.end()));
            }
        }

        List<ChunkPaths> result = new ArrayList<>();
        filenamesByRuntime.forEach((runtime, filenames) -> {
            // assigned more than once or not a literal: probably set by code we can't evaluate
            List<PublicPath> assignments = publicPaths.getOrDefault(runtime, List.of());
            if (assignments.size() != 1 || assignments.get(0) == null) {
                return;
            }
            PublicPath publicPath = assignments.get(0);
            if (publicPath.auto()) {
                // relative to the script's directory
                Set<String> relative = new LinkedHashSet<>();
                filenames.forEach(f -> relative.add("./" + publicPath.value() + f));
                result.add(new ChunkPaths(null, relative));
            } else {
                result.add(new ChunkPaths(publicPath.value(), filenames));
            }
        });
        return result;
    }

    /**
     * A runtime's public path: value, or if auto is set, the script's own
     * directory followed by value (webpack's automatic public path).
     */
    private record PublicPath(String value, boolean auto) {}

    /**
     * Returns the name before the dot at index, like r in r.u=, or null if
     * there isn't a plain identifier there.
     */
    private static String runtimeName(CharSequence script, int dot) {
        int start = dot;
        while (start > 0 && isIdentifierPart(script.charAt(start - 1))) {
            start--;
        }
        if (start == dot || Character.isDigit(script.charAt(start))
                || (start > 0 && script.charAt(start - 1) == '.')) {
            return null;
        }
        return script.subSequence(start, dot).toString();
    }

    /**
     * Returns the public path assigned by the code from start to end, or null
     * if it isn't one we understand.
     */
    private static PublicPath publicPath(CharSequence script, int start, int end) {
        String literal = new Parser(script, end).stringLiteral();
        if (literal != null) {
            return new PublicPath(literal, false);
        }
        int from = Math.max(0, start - AUTO_PUBLIC_PATH_LOOKBEHIND);
        if (!script.subSequence(from, start).toString()
                .contains(AUTO_PUBLIC_PATH_ERROR)) {
            return null;
        }
        String suffix = new Parser(script, end).autoPublicPathSuffix();
        return suffix == null ? null : new PublicPath(suffix, true);
    }

    private static final Object UNDEFINED = new Object();

    private static final class Invalid extends Exception {
        Invalid() {
            super(null, null, false, false);
        }
    }

    private static final Invalid INVALID = new Invalid();

    @FunctionalInterface
    private interface Expr {
        Object eval(Object param) throws Invalid;
    }

    private record Constant(Object value) implements Expr {
        @Override
        public Object eval(Object param) {
            return value;
        }
    }

    private static final Expr PARAM = param -> param;

    private static final class Parser {
        private final CharSequence s;
        private int pos;
        private int depth;
        private int steps;
        private String param;
        // chunk ids: the keys of object literals and the values compared with the parameter
        private final Set<Object> ids = new LinkedHashSet<>();

        Parser(CharSequence s, int pos) {
            this.s = s;
            this.pos = pos;
        }

        /** Parses a whole string literal expression, or returns null. */
        String stringLiteral() {
            try {
                Object value = primary();
                return value instanceof Constant c && c.value() instanceof String str && atEnd()
                        ? str : null;
            } catch (Invalid e) {
                return null;
            }
        }

        /**
         * Parses the right-hand side of webpack's automatic public path
         * assignment, a variable optionally followed by a relative path like
         * {@code e+"../"}, and returns that path, or null. Rspack also strips
         * the script's filename here, like {@code e=e.replace(/\/[^/]+$/,"/")}.
         */
        String autoPublicPathSuffix() {
            try {
                identifier();
                if (!lookingAt("==") && accept("=")) {
                    identifier();
                }
                while (acceptReplaceCall()) {
                    // these strip the script's filename, leaving its directory
                }
                String suffix = "";
                if (accept("+") && primary() instanceof Constant c
                        && c.value() instanceof String str) {
                    suffix = str;
                }
                return atEnd() ? suffix : null;
            } catch (Invalid e) {
                return null;
            }
        }

        /**
         * Parses a chunk filename function, {@code e=>...} or
         * {@code function(e){if(...)return ...;return ...}}, and returns the
         * filenames it gives for its chunk ids, or nothing if it isn't a function
         * we understand.
         */
        Set<String> filenames() {
            Set<String> filenames = new LinkedHashSet<>();
            try {
                Expr body;
                if (acceptWord("function")) {
                    expect("(");
                    param = identifier();
                    expect(")");
                    expect("{");
                    body = block();
                } else {
                    boolean parenthesized = accept("(");
                    param = identifier();
                    if (parenthesized) {
                        expect(")");
                    }
                    expect("=>");
                    body = accept("{") ? block() : conditional();
                }
                if (!atEnd()) {
                    return filenames;
                }
                // a function that ignores its parameter, like e=>"main.css"
                Set<Object> args = ids.isEmpty() ? Set.of(UNDEFINED) : ids;
                for (Object id : args) {
                    try {
                        if (body.eval(id) instanceof String filename) {
                            filenames.add(filename);
                        }
                    } catch (Invalid e) {
                        if (steps > MAX_STEPS) {
                            throw e;
                        }
                        // no file for this id
                    }
                }
            } catch (Invalid e) {
                filenames.clear();
            }
            return filenames;
        }

        private void step() throws Invalid {
            if (++steps > MAX_STEPS) {
                throw INVALID;
            }
        }

        private void enter() throws Invalid {
            if (++depth > MAX_DEPTH) {
                throw INVALID;
            }
        }

        /** Parses a conditional expression, or a chain of them like a?b:c?d:e. */
        private Expr conditional() throws Invalid {
            enter();
            List<Expr> tests = new ArrayList<>();
            List<Expr> results = new ArrayList<>();
            Expr expr = or();
            while (!lookingAt("??") && !lookingAt("?.") && accept("?")) {
                tests.add(expr);
                results.add(conditional());
                expect(":");
                expr = or();
            }
            depth--;
            return chain(tests, results, expr);
        }

        /** Parses a function body of {@code if(...)return ...;} statements and a final return. */
        private Expr block() throws Invalid {
            List<Expr> tests = new ArrayList<>();
            List<Expr> results = new ArrayList<>();
            while (acceptWord("if")) {
                expect("(");
                tests.add(conditional());
                expect(")");
                results.add(returnStatement());
            }
            Expr otherwise = lookingAt("}") ? new Constant(UNDEFINED) : returnStatement();
            expect("}");
            return chain(tests, results, otherwise);
        }

        private Expr returnStatement() throws Invalid {
            if (!acceptWord("return")) {
                throw INVALID;
            }
            Expr expr = conditional();
            accept(";");
            return expr;
        }

        private Expr chain(List<Expr> tests, List<Expr> results, Expr otherwise) {
            if (tests.isEmpty()) {
                return otherwise;
            }
            return v -> {
                for (int i = 0; i < tests.size(); i++) {
                    step();
                    if (truthy(tests.get(i).eval(v))) {
                        return results.get(i).eval(v);
                    }
                }
                return otherwise.eval(v);
            };
        }

        private Expr or() throws Invalid {
            Expr first = equality();
            if (!accept("||")) {
                return first;
            }
            List<Expr> operands = new ArrayList<>(List.of(first));
            do {
                operands.add(equality());
            } while (accept("||"));
            return v -> {
                Object value = null;
                for (Expr operand : operands) {
                    step();
                    value = operand.eval(v);
                    if (truthy(value)) {
                        break;
                    }
                }
                return value;
            };
        }

        private Expr equality() throws Invalid {
            Expr left = additive();
            boolean equal = accept("===");
            if (!equal && !accept("!==")) {
                return left;
            }
            Expr right = additive();
            if (left == PARAM && right instanceof Constant c) {
                ids.add(c.value());
            } else if (right == PARAM && left instanceof Constant c) {
                ids.add(c.value());
            }
            return v -> {
                step();
                return Objects.equals(left.eval(v), right.eval(v)) == equal;
            };
        }

        private Expr additive() throws Invalid {
            Expr first = member();
            if (lookingAt("++") || !accept("+")) {
                return first;
            }
            List<Expr> operands = new ArrayList<>(List.of(first));
            do {
                operands.add(member());
            } while (!lookingAt("++") && accept("+"));
            return v -> {
                Object value = operands.get(0).eval(v);
                for (int i = 1; i < operands.size(); i++) {
                    step();
                    value = concat(value, operands.get(i).eval(v));
                }
                return value;
            };
        }

        private Expr member() throws Invalid {
            Expr object = primary();
            if (!lookingAt("[")) {
                return object;
            }
            List<Expr> keys = new ArrayList<>();
            while (accept("[")) {
                keys.add(conditional());
                expect("]");
            }
            return v -> {
                Object value = object.eval(v);
                for (Expr key : keys) {
                    step();
                    if (!(value instanceof Map<?, ?> map)) {
                        throw INVALID;
                    }
                    value = map.get(propertyKey(key.eval(v)));
                    if (value == null) {
                        value = UNDEFINED;
                    }
                }
                return value;
            };
        }

        private Expr primary() throws Invalid {
            skipWhitespace();
            if (pos >= s.length()) {
                throw INVALID;
            }
            char c = s.charAt(pos);
            if (c == '"' || c == '\'') {
                return new Constant(string());
            } else if (c >= '0' && c <= '9') {
                return new Constant(number());
            } else if (accept("(")) {
                Expr expr = conditional();
                expect(")");
                return expr;
            } else if (accept("{")) {
                enter();
                Map<String, Object> object = object();
                depth--;
                return new Constant(object);
            }
            String identifier = identifier();
            if (identifier.equals(param)) {
                return PARAM;
            } else if (identifier.equals("void")) {
                // minifiers write undefined as void 0
                skipWhitespace();
                if (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    number();
                    return new Constant(UNDEFINED);
                }
            }
            throw INVALID;
        }

        private Map<String, Object> object() throws Invalid {
            Map<String, Object> map = new HashMap<>();
            while (!accept("}")) {
                skipWhitespace();
                if (pos >= s.length()) {
                    throw INVALID;
                }
                char c = s.charAt(pos);
                Object key = c == '"' || c == '\'' ? string()
                        : c >= '0' && c <= '9' ? number() : identifier();
                expect(":");
                if (!(primary() instanceof Constant value)) {
                    throw INVALID;
                }
                map.put(propertyKey(key), value.value());
                ids.add(key);
                if (!accept(",")) {
                    expect("}");
                    break;
                }
            }
            return map;
        }

        /** Parses a string literal, which webpack doesn't need to escape. */
        private String string() throws Invalid {
            char quote = s.charAt(pos++);
            int start = pos;
            while (pos < s.length() && s.charAt(pos) != quote) {
                char c = s.charAt(pos++);
                if (c == '\n' || c == '\\') {
                    throw INVALID;
                }
            }
            if (pos >= s.length()) {
                throw INVALID;
            }
            return s.subSequence(start, pos++).toString();
        }

        /** Parses an integer, which minifiers may write with an exponent, like 15e3. */
        private Long number() throws Invalid {
            int start = pos;
            int digits = digits();
            if (digits > 15 || (digits > 1 && s.charAt(start) == '0')) {
                throw INVALID;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                int exponentDigits = digits();
                if (exponentDigits == 0 || exponentDigits > 2) {
                    throw INVALID;
                }
            }
            if (pos < s.length() && (isIdentifierPart(s.charAt(pos)) || s.charAt(pos) == '.')) {
                throw INVALID;
            }
            try {
                return new BigDecimal(s.subSequence(start, pos).toString()).longValueExact();
            } catch (ArithmeticException e) {
                throw INVALID;
            }
        }

        private int digits() {
            int start = pos;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            return pos - start;
        }

        private String identifier() throws Invalid {
            skipWhitespace();
            int start = pos;
            if (pos < s.length() && !Character.isDigit(s.charAt(pos))) {
                while (pos < s.length() && isIdentifierPart(s.charAt(pos))) {
                    pos++;
                }
            }
            if (pos == start) {
                throw INVALID;
            }
            return s.subSequence(start, pos).toString();
        }

        private boolean acceptWord(String word) {
            skipWhitespace();
            int end = pos + word.length();
            if (lookingAt(word) && (end >= s.length() || !isIdentifierPart(s.charAt(end)))) {
                pos = end;
                return true;
            }
            return false;
        }

        private boolean atEnd() {
            skipWhitespace();
            return pos >= s.length() || ",;)}".indexOf(s.charAt(pos)) >= 0;
        }

        private void expect(String token) throws Invalid {
            if (!accept(token)) {
                throw INVALID;
            }
        }

        private boolean accept(String token) {
            if (lookingAt(token)) {
                pos += token.length();
                return true;
            }
            return false;
        }

        private boolean lookingAt(String token) {
            skipWhitespace();
            if (pos + token.length() > s.length()) {
                return false;
            }
            for (int i = 0; i < token.length(); i++) {
                if (s.charAt(pos + i) != token.charAt(i)) {
                    return false;
                }
            }
            return true;
        }

        private boolean acceptReplaceCall() {
            skipWhitespace();
            Matcher matcher = REPLACE_CALL.matcher(s).region(pos, s.length());
            if (matcher.lookingAt()) {
                pos = matcher.end();
                return true;
            }
            return false;
        }

        private void skipWhitespace() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static String propertyKey(Object key) throws Invalid {
        if (key instanceof String || key instanceof Long) {
            return key.toString();
        }
        throw INVALID;
    }

    private static Object concat(Object left, Object right) throws Invalid {
        if ((left instanceof String || right instanceof String)
                && (left instanceof String || left instanceof Long)
                && (right instanceof String || right instanceof Long)) {
            return left.toString() + right;
        }
        throw INVALID;
    }

    private static boolean truthy(Object value) {
        if (value == UNDEFINED) {
            return false;
        } else if (value instanceof Boolean b) {
            return b;
        } else if (value instanceof String s) {
            return !s.isEmpty();
        } else if (value instanceof Long n) {
            return n != 0;
        }
        return true;
    }
}
