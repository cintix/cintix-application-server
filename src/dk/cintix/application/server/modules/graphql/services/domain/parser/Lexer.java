package dk.cintix.application.server.modules.graphql.services.domain.parser;

import dk.cintix.application.server.modules.graphql.services.domain.GraphQLException;
import java.util.*;

public class Lexer {
    private final String text;
    private int pos = 0;

    public Lexer(String text) { this.text = text; }

    public List<Token> tokenize() {
        List<Token> tokens = new ArrayList<>();
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (Character.isWhitespace(c)) { pos++; continue; }

            switch (c) {
                case '{': tokens.add(new Token(TokenType.LBRACE, "{")); pos++; break;
                case '}': tokens.add(new Token(TokenType.RBRACE, "}")); pos++; break;
                case '(': tokens.add(new Token(TokenType.LPAREN, "(")); pos++; break;
                case ')': tokens.add(new Token(TokenType.RPAREN, ")")); pos++; break;
                case ':': tokens.add(new Token(TokenType.COLON, ":")); pos++; break;
                case ',': tokens.add(new Token(TokenType.COMMA, ",")); pos++; break;
                case '"': tokens.add(new Token(TokenType.STRING, readString())); break;
                default:
                    if (Character.isDigit(c)) {
                        tokens.add(new Token(TokenType.NUMBER, readNumber()));
                    } else if (Character.isLetter(c) || c == '_') {
                        String name = readName();
                        switch (name) {
                            case "true": tokens.add(new Token(TokenType.TRUE, name)); break;
                            case "false": tokens.add(new Token(TokenType.FALSE, name)); break;
                            case "null": tokens.add(new Token(TokenType.NULL, name)); break;
                            default: tokens.add(new Token(TokenType.NAME, name)); break;
                        }
                    } else {
                        throw new GraphQLException("Unexpected char: " + c + " at " + pos);
                    }
            }
        }
        tokens.add(new Token(TokenType.EOF, ""));
        return tokens;
    }

    private String readString() {
        pos++; // skip "
        StringBuilder sb = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\') {
                if (pos >= text.length()) {
                    throw new GraphQLException("Unterminated string");
                }
                char escaped = text.charAt(pos++);
                switch (escaped) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u': sb.append(readUnicodeEscape()); break;
                    default:
                        throw new GraphQLException("Invalid escape sequence: \\" + escaped + " at " + (pos - 1));
                }
            } else {
                sb.append(c);
            }
        }
        throw new GraphQLException("Unterminated string");
    }

    private char readUnicodeEscape() {
        if (pos + 4 > text.length()) {
            throw new GraphQLException("Incomplete unicode escape at " + pos);
        }
        int value = 0;
        for (int index = 0; index < 4; index++) {
            char digit = text.charAt(pos++);
            int parsed = Character.digit(digit, 16);
            if (parsed < 0) {
                throw new GraphQLException("Invalid unicode escape digit: " + digit + " at " + (pos - 1));
            }
            value = (value << 4) | parsed;
        }
        return (char) value;
    }

    private String readNumber() {
        StringBuilder sb = new StringBuilder();
        while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
            sb.append(text.charAt(pos++));
        }
        return sb.toString();
    }

    private String readName() {
        StringBuilder sb = new StringBuilder();
        while (pos < text.length() && (Character.isLetterOrDigit(text.charAt(pos)) || text.charAt(pos) == '_')) {
            sb.append(text.charAt(pos++));
        }
        return sb.toString();
    }
}
