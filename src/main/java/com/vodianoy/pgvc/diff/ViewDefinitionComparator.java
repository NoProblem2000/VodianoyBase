package com.vodianoy.pgvc.diff;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Compares view definitions from different PostgreSQL versions.
 *
 * <p>PostgreSQL 16 deliberately changed the view deparser: unnecessary column qualifiers and the hidden OLD/NEW
 * range-table entries of views were removed, so a view defined as {@code CREATE VIEW v AS SELECT c FROM t} is printed
 * as {@code SELECT t.c FROM t} on PG 14/15 and as {@code SELECT c FROM t} on PG 16/17. Parentheses and whitespace are
 * deparser cosmetics as well. This comparator ignores only such non-semantic qualifier differences, and only when
 * both definitions are otherwise token-for-token equal. A qualifier can be omitted when the other definition has the
 * plain identifier there, the qualifier belongs to a relation of this query and the reference is in an expression
 * context (not in a FROM/JOIN relation or schema name). A genuinely different qualifier (a.id vs b.id) is never
 * ignored.
 */
final class ViewDefinitionComparator {

    private ViewDefinitionComparator() {
    }

    static boolean equivalent(String left, String right) {
        String l = left == null ? "" : left;
        String r = right == null ? "" : right;
        List<Token> a = tokenize(l);
        List<Token> b = tokenize(r);
        if (sameSequence(a, b)) {
            return true;
        }
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        Analysis analysisA = analyze(a);
        Analysis analysisB = analyze(b);
        return matches(a, analysisA, b, analysisB);
    }

    private static boolean sameSequence(List<Token> a, List<Token> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!sameToken(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Dynamic programming over token positions. Normal tokens must be equal. Additionally one side may drop an
     * optional table qualifier ({@code q . col}) at an expression position when the other side uses the plain
     * {@code col}.
     */
    private static boolean matches(List<Token> a, Analysis aa, List<Token> b, Analysis ab) {
        int n = a.size();
        int m = b.size();
        boolean[][] dp = new boolean[n + 1][m + 1];
        dp[n][m] = true;
        for (int i = n; i >= 0; i--) {
            for (int j = m; j >= 0; j--) {
                if (i == n && j == m) {
                    continue;
                }
                boolean ok = false;
                if (i < n && j < m && sameToken(a.get(i), b.get(j))) {
                    ok = dp[i + 1][j + 1];
                }
                if (!ok && canDropQualifier(a, aa, i, b, j)) {
                    ok = dp[i + 2][j];
                }
                if (!ok && canDropQualifier(b, ab, j, a, i)) {
                    ok = dp[i][j + 2];
                }
                dp[i][j] = ok;
            }
        }
        return dp[0][0];
    }

    private static boolean canDropQualifier(List<Token> side, Analysis analysis, int at,
                                            List<Token> other, int otherAt) {
        if (otherAt >= other.size() || at + 2 >= side.size() || !analysis.expression[at]) {
            return false;
        }
        Token qualifier = side.get(at);
        Token dot = side.get(at + 1);
        Token column = side.get(at + 2);
        if (!isIdentifier(qualifier) || !isSymbol(dot, ".") || (!isIdentifier(column) && !isSymbol(column, "*"))) {
            return false;
        }
        return analysis.fromNames.contains(qualifier.value) && sameToken(column, other.get(otherAt));
    }

    // ------------------------------------------------------------------ tokens

    private enum Kind {
        WORD, QUOTED_IDENT, STRING, NUMBER, SYMBOL
    }

    private record Token(Kind kind, String value) {
    }

    private static boolean isIdentifier(Token token) {
        return token.kind == Kind.WORD || token.kind == Kind.QUOTED_IDENT;
    }

    private static boolean isSymbol(Token token, String symbol) {
        return token.kind == Kind.SYMBOL && token.value.equals(symbol);
    }

    private static boolean sameToken(Token a, Token b) {
        if (isIdentifier(a) && isIdentifier(b)) {
            return a.value.equals(b.value);
        }
        return a.kind == b.kind && a.value.equals(b.value);
    }

    private static List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int depth = 1;
                i += 2;
                while (i < n && depth > 0) {
                    if (i + 1 < n && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                        depth++;
                        i += 2;
                    } else if (i + 1 < n && sql.charAt(i) == '*' && sql.charAt(i + 1) == '/') {
                        depth--;
                        i += 2;
                    } else {
                        i++;
                    }
                }
                continue;
            }
            if (c == '\'') {
                int start = i;
                boolean backslashEscapes = start > 0 && (sql.charAt(start - 1) == 'E' || sql.charAt(start - 1) == 'e')
                        && (start == 1 || !isWordPart(sql.charAt(start - 2)));
                i++;
                while (i < n) {
                    char d = sql.charAt(i);
                    if (backslashEscapes && d == '\\') {
                        i += 2;
                        continue;
                    }
                    if (d == '\'') {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                tokens.add(new Token(Kind.STRING, sql.substring(start, Math.min(i, n))));
                continue;
            }
            if (c == '"') {
                int start = i;
                i++;
                StringBuilder name = new StringBuilder();
                while (i < n) {
                    char d = sql.charAt(i);
                    if (d == '"') {
                        if (i + 1 < n && sql.charAt(i + 1) == '"') {
                            name.append('"');
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    name.append(d);
                    i++;
                }
                tokens.add(new Token(Kind.QUOTED_IDENT, name.toString()));
                if (i == start + 1) {
                    // an unterminated quote: keep something deterministic
                    tokens.add(new Token(Kind.SYMBOL, "\""));
                }
                continue;
            }
            if (c == '$') {
                int start = i;
                int tagEnd = dollarTagEnd(sql, i);
                if (tagEnd > 0) {
                    String tag = sql.substring(i, tagEnd);
                    int end = sql.indexOf(tag, tagEnd);
                    if (end >= 0) {
                        i = end + tag.length();
                        tokens.add(new Token(Kind.STRING, sql.substring(start, i)));
                        continue;
                    }
                }
                tokens.add(new Token(Kind.SYMBOL, "$"));
                i++;
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(sql.charAt(i + 1)))) {
                int start = i;
                i++;
                while (i < n && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_'
                        || sql.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(new Token(Kind.NUMBER, sql.substring(start, i).toLowerCase(Locale.ROOT)));
                continue;
            }
            if (isWordStart(c)) {
                int start = i;
                i++;
                while (i < n && isWordPart(sql.charAt(i))) {
                    i++;
                }
                tokens.add(new Token(Kind.WORD, sql.substring(start, i).toLowerCase(Locale.ROOT)));
                continue;
            }
            if (isOperatorChar(c)) {
                int start = i;
                i++;
                while (i < n && isOperatorChar(sql.charAt(i))) {
                    i++;
                }
                tokens.add(new Token(Kind.SYMBOL, sql.substring(start, i)));
                continue;
            }
            tokens.add(new Token(Kind.SYMBOL, String.valueOf(c)));
            i++;
        }
        return tokens;
    }

    private static int dollarTagEnd(String sql, int start) {
        int i = start + 1;
        if (i < sql.length() && sql.charAt(i) == '$') {
            return i + 1;
        }
        if (i >= sql.length() || !isWordStart(sql.charAt(i))) {
            return -1;
        }
        i++;
        while (i < sql.length() && isWordPart(sql.charAt(i)) && sql.charAt(i) != '$') {
            i++;
        }
        return i < sql.length() && sql.charAt(i) == '$' ? i + 1 : -1;
    }

    private static boolean isWordStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isOperatorChar(char c) {
        return "+-*/<>=~!@#%^&|`?:\\".indexOf(c) >= 0;
    }

    // ------------------------------------------------------------------ expression / FROM context

    private enum Context {
        OTHER, EXPRESSION, FROM_RELATION
    }

    private record Analysis(boolean[] expression, Set<String> fromNames) {
    }

    private static final class Frame {
        boolean query;
        boolean inFrom;
        Context context;

        Frame(boolean query, boolean inFrom, Context context) {
            this.query = query;
            this.inFrom = inFrom;
            this.context = context;
        }
    }

    private static final Set<String> EXPRESSION_CLAUSES = Set.of(
            "where", "group", "having", "qualify", "window", "order", "limit", "offset", "fetch", "for",
            "returning");
    private static final Set<String> SET_OPERATIONS = Set.of("union", "intersect", "except");
    private static final Set<String> NOT_FUNCTION_NAMES = Set.of(
            "from", "join", "on", "using", "where", "group", "having", "order", "limit", "offset", "fetch", "for",
            "union", "intersect", "except", "only", "lateral", "as", "inner", "left", "right", "full", "cross",
            "natural", "outer", "select", "with", "returning");

    private static Analysis analyze(List<Token> tokens) {
        boolean[] expression = new boolean[tokens.size()];
        Set<String> fromNames = new HashSet<>();
        Deque<Frame> stack = new ArrayDeque<>();
        stack.push(new Frame(false, false, Context.OTHER));
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            Frame frame = stack.peek();
            if (isSymbol(token, "(") || isSymbol(token, "[")) {
                Frame child;
                Token previous = i > 0 ? tokens.get(i - 1) : null;
                boolean functionCall = frame.query && frame.context == Context.FROM_RELATION
                        && previous != null && isIdentifier(previous) && !NOT_FUNCTION_NAMES.contains(previous.value);
                if (functionCall) {
                    child = new Frame(false, false, Context.EXPRESSION);
                } else if (frame.query && frame.context == Context.FROM_RELATION) {
                    // a parenthesized join tree, LATERAL subquery or (SELECT ...) in FROM
                    child = new Frame(true, true, Context.FROM_RELATION);
                } else {
                    child = new Frame(false, false, frame.context);
                }
                expression[i] = frame.context == Context.EXPRESSION;
                stack.push(child);
                continue;
            }
            if (isSymbol(token, ")") || isSymbol(token, "]")) {
                expression[i] = frame.context == Context.EXPRESSION;
                if (stack.size() > 1) {
                    stack.pop();
                }
                continue;
            }
            if (token.kind == Kind.WORD) {
                String word = token.value;
                if ("select".equals(word)) {
                    frame.query = true;
                    frame.inFrom = false;
                    frame.context = Context.EXPRESSION;
                } else if ("values".equals(word)) {
                    frame.query = true;
                    frame.inFrom = false;
                    frame.context = Context.EXPRESSION;
                } else if (frame.query) {
                    if ("from".equals(word)) {
                        frame.context = Context.FROM_RELATION;
                        frame.inFrom = true;
                    } else if (frame.inFrom) {
                        if ("join".equals(word)) {
                            frame.context = Context.FROM_RELATION;
                        } else if ("on".equals(word)) {
                            frame.context = Context.EXPRESSION;
                        } else if ("using".equals(word)) {
                            frame.context = Context.OTHER;
                        } else if (SET_OPERATIONS.contains(word)) {
                            frame.inFrom = false;
                            frame.context = Context.OTHER;
                        } else if (EXPRESSION_CLAUSES.contains(word)) {
                            frame.inFrom = false;
                            frame.context = Context.EXPRESSION;
                        }
                    } else if (EXPRESSION_CLAUSES.contains(word)) {
                        frame.context = Context.EXPRESSION;
                    } else if (SET_OPERATIONS.contains(word)) {
                        frame.context = Context.OTHER;
                    }
                }
            } else if (isSymbol(token, ",") && frame.query && frame.inFrom) {
                frame.context = Context.FROM_RELATION;
            }
            expression[i] = frame.context == Context.EXPRESSION;
            if (frame.query && frame.inFrom && frame.context == Context.FROM_RELATION && isIdentifier(token)) {
                // The qualifier of a column is the table name or alias, not a schema prefix.
                boolean followedByDot = i + 1 < tokens.size() && isSymbol(tokens.get(i + 1), ".");
                if (!followedByDot) {
                    fromNames.add(token.value);
                }
            }
        }
        return new Analysis(expression, fromNames);
    }
}
