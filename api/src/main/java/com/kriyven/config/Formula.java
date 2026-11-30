package com.kriyven.config;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * A deliberately tiny arithmetic language for computed fields: decimal literals, field keys, {@code + - * /},
 * unary minus and parentheses. No functions, no strings, no side effects — it cannot execute code.
 */
public final class Formula {

    public static final int MAX_LENGTH = 300;
    private static final int MAX_DEPTH = 30;

    private final Node root;
    private final Set<String> references;

    private Formula(Node root, Set<String> references) {
        this.root = root;
        this.references = Collections.unmodifiableSet(references);
    }

    public static Formula parse(String text) {
        if (text == null || text.isBlank()) {
            throw new FormulaException("Formula is empty");
        }
        if (text.length() > MAX_LENGTH) {
            throw new FormulaException("Formula is longer than " + MAX_LENGTH + " characters");
        }
        Parser p = new Parser(tokenize(text));
        Node node = p.expression(0);
        if (p.pos != p.tokens.size()) {
            throw new FormulaException("Unexpected '" + p.tokens.get(p.pos).text + "'");
        }
        return new Formula(node, p.refs);
    }

    public Set<String> references() {
        return references;
    }

    /** Missing values count as zero; division by zero yields {@code null}. */
    public BigDecimal evaluate(Function<String, BigDecimal> lookup) {
        try {
            return root.eval(name -> {
                BigDecimal v = lookup.apply(name);
                return v == null ? BigDecimal.ZERO : v;
            });
        } catch (ArithmeticException e) {
            return null;
        }
    }

    public static final class FormulaException extends RuntimeException {
        public FormulaException(String message) {
            super(message);
        }
    }

    private interface Node {
        BigDecimal eval(Function<String, BigDecimal> lookup);
    }

    private record Token(char kind, String text) {
    }

    private static List<Token> tokenize(String s) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if ("+-*/()".indexOf(c) >= 0) {
                out.add(new Token(c, String.valueOf(c)));
                i++;
            } else if (Character.isDigit(c) || c == '.') {
                int start = i;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) {
                    i++;
                }
                out.add(new Token('n', s.substring(start, i)));
            } else if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) {
                    i++;
                }
                out.add(new Token('i', s.substring(start, i)));
            } else {
                throw new FormulaException("Unsupported character '" + c + "'");
            }
        }
        return out;
    }

    private static final class Parser {
        final List<Token> tokens;
        final Set<String> refs = new LinkedHashSet<>();
        int pos;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        Token peek() {
            return pos < tokens.size() ? tokens.get(pos) : null;
        }

        Node expression(int depth) {
            guard(depth);
            Node left = term(depth + 1);
            while (peek() != null && (peek().kind == '+' || peek().kind == '-')) {
                char op = tokens.get(pos++).kind;
                Node l = left;
                Node r = term(depth + 1);
                left = op == '+' ? lk -> l.eval(lk).add(r.eval(lk)) : lk -> l.eval(lk).subtract(r.eval(lk));
            }
            return left;
        }

        Node term(int depth) {
            guard(depth);
            Node left = factor(depth + 1);
            while (peek() != null && (peek().kind == '*' || peek().kind == '/')) {
                char op = tokens.get(pos++).kind;
                Node l = left;
                Node r = factor(depth + 1);
                left = op == '*'
                        ? lk -> l.eval(lk).multiply(r.eval(lk), MathContext.DECIMAL64)
                        : lk -> l.eval(lk).divide(r.eval(lk), MathContext.DECIMAL64);
            }
            return left;
        }

        Node factor(int depth) {
            guard(depth);
            Token t = peek();
            if (t == null) {
                throw new FormulaException("Formula ends unexpectedly");
            }
            pos++;
            switch (t.kind) {
                case 'n' -> {
                    try {
                        BigDecimal value = new BigDecimal(t.text);
                        return lk -> value;
                    } catch (NumberFormatException e) {
                        throw new FormulaException("Invalid number '" + t.text + "'");
                    }
                }
                case 'i' -> {
                    refs.add(t.text);
                    String name = t.text;
                    return lk -> lk.apply(name);
                }
                case '-' -> {
                    Node inner = factor(depth + 1);
                    return lk -> inner.eval(lk).negate();
                }
                case '(' -> {
                    Node inner = expression(depth + 1);
                    Token close = peek();
                    if (close == null || close.kind != ')') {
                        throw new FormulaException("Missing ')'");
                    }
                    pos++;
                    return inner;
                }
                default -> throw new FormulaException("Unexpected '" + t.text + "'");
            }
        }

        void guard(int depth) {
            if (depth > MAX_DEPTH) {
                throw new FormulaException("Formula is nested too deeply");
            }
        }
    }
}
