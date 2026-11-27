package serverhaven.core;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Edits a .properties file in place, keeping comments, blank lines and key order. */
public final class PropertiesFile {
    private final List<String> lines;
    private final Charset charset;

    private PropertiesFile(List<String> lines, Charset charset) {
        this.lines = lines;
        this.charset = charset;
    }

    public static PropertiesFile empty() {
        return new PropertiesFile(new ArrayList<>(), StandardCharsets.UTF_8);
    }

    /** Reads a properties file. */
    public static PropertiesFile load(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        Charset charset = StandardCharsets.UTF_8;
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            charset = StandardCharsets.ISO_8859_1;
            text = new String(bytes, charset);
        }
        return new PropertiesFile(new ArrayList<>(text.lines().toList()), charset);
    }

    public void save(Path path) throws IOException {
        Files.write(path, lines, charset);
    }

    /** The unescaped value for a key, or null if it isn't set. */
    public String get(String key) {
        for (String line : lines) {
            if (key.equals(keyOf(line))) {
                return valueOf(line);
            }
        }
        return null;
    }

    public void set(String key, String value) {
        String newLine = key + "=" + escapeValue(value);
        for (int i = 0; i < lines.size(); i++) {
            if (key.equals(keyOf(lines.get(i)))) {
                lines.set(i, newLine);
                return;
            }
        }
        lines.add(newLine);
    }

    /** Escapes a value the way {@link Properties#store} would. */
    static String escapeValue(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case ' ' -> sb.append(i == 0 ? "\\ " : " ");
                default -> {
                    if (c < 0x20 || c > 0x7e) {
                        sb.append(String.format("\\u%04X", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String keyOf(String line) {
        String t = line.stripLeading();
        if (t.isEmpty() || t.charAt(0) == '#' || t.charAt(0) == '!') {
            return null;
        }
        int end = 0;
        while (end < t.length()) {
            char c = t.charAt(end);
            if (c == '=' || c == ':' || Character.isWhitespace(c)) {
                break;
            }
            end++;
        }
        return t.substring(0, end);
    }

    private static String valueOf(String line) {
        Properties p = new Properties();
        try {
            p.load(new StringReader(line));
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        return p.stringPropertyNames().stream().findFirst().map(p::getProperty).orElse("");
    }
}
