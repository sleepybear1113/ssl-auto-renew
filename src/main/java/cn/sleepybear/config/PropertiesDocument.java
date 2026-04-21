package cn.sleepybear.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 按行维护的 properties 文档模型，能够保留注释与空行。
 */
public final class PropertiesDocument {
    private final List<Entry> entries;
    private final boolean trailingNewline;

    private PropertiesDocument(List<Entry> entries, boolean trailingNewline) {
        this.entries = entries;
        this.trailingNewline = trailingNewline;
    }

    /**
     * 从磁盘加载 properties 文档。
     *
     * @param path 文件路径
     * @return 文档对象
     * @throws IOException 读取文件失败时抛出
     */
    public static PropertiesDocument load(Path path) throws IOException {
        Objects.requireNonNull(path, "path 不能为空");
        if (!Files.exists(path)) {
            return fromText("");
        }
        return fromText(Files.readString(path, StandardCharsets.UTF_8));
    }

    /**
     * 根据纯文本创建文档对象。
     *
     * @param text 原始文本
     * @return 解析后的文档对象
     */
    public static PropertiesDocument fromText(String text) {
        String normalized = text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
        boolean trailingNewline = normalized.endsWith("\n");
        List<String> lines = new ArrayList<>(Arrays.asList(normalized.split("\n", -1)));
        if (trailingNewline && !lines.isEmpty()) {
            lines.removeLast();
        }

        List<Entry> entries = new ArrayList<>(lines.size());
        for (String line : lines) {
            entries.add(parseLine(line));
        }
        return new PropertiesDocument(entries, trailingNewline);
    }

    /**
     * 读取指定属性值。
     *
     * @param key 属性键
     * @return 命中的属性值
     */
    public Optional<String> getProperty(String key) {
        Objects.requireNonNull(key, "key 不能为空");
        for (Entry entry : entries) {
            if (entry.type == LineType.PROPERTY && key.equals(entry.key)) {
                return Optional.ofNullable(entry.value);
            }
        }
        return Optional.empty();
    }

    /**
     * 判断是否存在满足条件的属性键。
     *
     * @param predicate 键匹配谓词
     * @return 命中任一属性时返回 {@code true}
     */
    public boolean hasPropertyMatching(Predicate<String> predicate) {
        Objects.requireNonNull(predicate, "predicate 不能为空");
        for (Entry entry : entries) {
            if (entry.type == LineType.PROPERTY && predicate.test(entry.key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 更新现有属性或在文档尾部追加新属性。
     *
     * @param key   属性键
     * @param value 属性值
     */
    public void setProperty(String key, String value) {
        Objects.requireNonNull(key, "key 不能为空");
        String normalizedValue = value == null ? "" : value;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.type == LineType.PROPERTY && key.equals(entry.key)) {
                entries.set(i, Entry.property(key, normalizedValue));
                return;
            }
        }
        if (!entries.isEmpty() && entries.getLast().type != LineType.BLANK) {
            entries.add(Entry.blank());
        }
        entries.add(Entry.property(key, normalizedValue));
    }

    /**
     * 在文档尾部追加注释行。
     *
     * @param comment 注释内容
     */
    public void appendComment(String comment) {
        String text = comment == null ? "#" : comment;
        if (!text.startsWith("#") && !text.startsWith("!")) {
            text = "# " + text;
        }
        entries.add(Entry.raw(LineType.COMMENT, text, null, null));
    }

    /**
     * 在文档尾部追加空行，但避免产生连续多余空行。
     */
    public void appendBlankLine() {
        if (entries.isEmpty() || entries.getLast().type == LineType.BLANK) {
            return;
        }
        entries.add(Entry.blank());
    }

    /**
     * 将文档重新序列化为文本。
     *
     * @return properties 文本内容
     */
    public String toText() {
        StringBuilder sb = new StringBuilder(Math.max(64, entries.size() * 24));
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(entries.get(i).raw);
        }
        if (trailingNewline || !entries.isEmpty()) {
            sb.append('\n');
        }
        return sb.toString();
    }

    /**
     * 将原始文本行解析为内部条目。
     */
    private static Entry parseLine(String line) {
        String raw = line == null ? "" : line;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return Entry.blank();
        }
        if (trimmed.startsWith("#") || trimmed.startsWith("!")) {
            return Entry.raw(LineType.COMMENT, raw, null, null);
        }

        int separator = findSeparator(raw);
        if (separator < 0) {
            return Entry.raw(LineType.RAW, raw, null, null);
        }
        String key = raw.substring(0, separator).trim();
        if (key.isEmpty()) {
            return Entry.raw(LineType.RAW, raw, null, null);
        }
        String value = raw.substring(separator + 1).stripLeading();
        return Entry.raw(LineType.PROPERTY, raw, key, value);
    }

    /**
     * 查找属性分隔符位置，支持转义字符。
     */
    private static int findSeparator(String raw) {
        boolean escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '=' || c == ':') {
                return i;
            }
        }
        return -1;
    }

    private enum LineType {
        PROPERTY,
        COMMENT,
        BLANK,
        RAW
    }

    private record Entry(LineType type, String raw, String key, String value) {

        private static Entry property(String key, String value) {
            return new Entry(LineType.PROPERTY, key + "=" + value, key, value);
        }

        private static Entry blank() {
            return new Entry(LineType.BLANK, "", null, null);
        }

        private static Entry raw(LineType type, String raw, String key, String value) {
            return new Entry(type, raw, key, value);
        }
    }
}

