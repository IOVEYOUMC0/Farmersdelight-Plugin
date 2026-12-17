package com.huidu.farmersdelight.util.yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.Function;

/**
 * One YAML file's edits, applied to the text itself.
 */
public final class YamlFileTransaction {

    /** One edit on one YAML path. The path is a list of keys, never a dotted string, so ids may contain dots. */
    public sealed interface Edit permits SetValue, RemoveValue, UpdateValue {
    }

    /** Writes the value at the path, creating the entry and its missing parents when they are absent. */
    public record SetValue(List<String> path, Object value) implements Edit {

        public SetValue {
            path = List.copyOf(Objects.requireNonNull(path, "path"));
            if (path.isEmpty()) {
                throw new IllegalArgumentException("An edit needs a key to write");
            }
        }
    }

    /** Removes the entry at the path, together with a comment block that belongs to it alone. */
    public record RemoveValue(List<String> path) implements Edit {

        public RemoveValue {
            path = List.copyOf(Objects.requireNonNull(path, "path"));
            if (path.isEmpty()) {
                throw new IllegalArgumentException("An edit needs a key to remove");
            }
        }
    }

    /** Resolves a value from the current file while holding its transaction lock; null removes the entry. */
    public record UpdateValue(List<String> path, Function<String, Object> update) implements Edit {
        public UpdateValue {
            path = List.copyOf(Objects.requireNonNull(path, "path"));
            Objects.requireNonNull(update, "update");
            if (path.isEmpty()) {
                throw new IllegalArgumentException("An edit needs a key to update");
            }
        }
    }

    /** Renders one block for the value; the transaction supplies the key, the indentation and the line ending. */
    public interface ValueWriter {

        String block(String key, Object value, int depth);
    }

    /** Checks the text an edit produced before it replaces the file; null means the text is good to write. */
    public interface Check {

        String problem(String text);
    }

    /** Whether the file was replaced, and why it was not. */
    public record Outcome(boolean written, String reason) {

        public static Outcome ok() {
            return new Outcome(true, null);
        }

        public static Outcome refused(String reason) {
            return new Outcome(false, reason);
        }
    }

    /** Two edits of one file never overlap: the whole read-edit-check-write runs under this file's monitor. */
    private static final ConcurrentHashMap<Path, Object> LOCKS = new ConcurrentHashMap<>();

    private static final Pattern PLAIN_KEY = Pattern.compile("[A-Za-z0-9_.:-]+");
    private static final Pattern KEY_LINE = Pattern.compile(
            "([A-Za-z0-9_.:-]+|'[A-Za-z0-9_.:-]+'|\"[A-Za-z0-9_.:-]+\")[ \\t]*:(?=\\s|$)(.*)");
    private static final Pattern BLOCK_SCALAR = Pattern.compile("[|>][+\\-0-9]*");
    private static final Pattern DOCUMENT_MARKER = Pattern.compile("(---|\\.\\.\\.)\\s*(#.*)?");

    private YamlFileTransaction() {
    }

    /** Commits a validated pack migration only against the exact source it inspected. */
    public static void replaceWithBackup(Path file, String expected, String replacement) throws IOException {
        Path target = file.toAbsolutePath().normalize();
        synchronized (LOCKS.computeIfAbsent(target, ignored -> new Object())) {
            if (!Files.readString(target).equals(expected)) {
                throw new IOException(target + " changed during migration");
            }
            if (expected.equals(replacement)) return;
            Path backup = Files.createTempFile(target.getParent(), target.getFileName() + ".", ".bak");
            Files.writeString(backup, expected);
            writeAtomically(target, replacement);
        }
    }

    /** Applies every edit in order, then writes the result atomically. A null check skips the verification. */
    public static Outcome apply(Path file, List<Edit> edits, ValueWriter writer, Check check) {
        if (file == null || edits == null || edits.isEmpty() || writer == null) {
            return Outcome.refused("nothing to write");
        }
        Path target = file.toAbsolutePath().normalize();
        Object lock = LOCKS.computeIfAbsent(target, ignored -> new Object());
        synchronized (lock) {
            try {
                String original = Files.isRegularFile(target)
                        ? Files.readString(target, StandardCharsets.UTF_8) : "";
                String eol = eolOf(original);
                String unsupported = unsupportedShape(original);
                if (unsupported != null) {
                    return Outcome.refused(unsupported);
                }
                String produced = original;
                for (Edit edit : edits) {
                    produced = applyEdit(produced, edit, writer, eol);
                }
                if (check != null) {
                    String problem = check.problem(produced);
                    if (problem != null) {
                        return Outcome.refused(problem);
                    }
                }
                if (produced.equals(original)) {
                    // The file already says exactly this, so a repeated edit writes nothing at all.
                    return Outcome.ok();
                }
                writeAtomically(target, produced);
                return Outcome.ok();
            } catch (Refused refused) {
                return Outcome.refused(refused.getMessage());
            } catch (IOException | RuntimeException failure) {
                String reason = failure.getMessage();
                return Outcome.refused(reason == null ? failure.getClass().getSimpleName() : reason);
            }
        }
    }

    private static String applyEdit(String text, Edit edit, ValueWriter writer, String eol) {
        if (edit instanceof UpdateValue update) {
            Object value = update.update().apply(text);
            edit = value == null ? new RemoveValue(update.path()) : new SetValue(update.path(), value);
        }
        List<String> path;
        Object value;
        String replacement;
        if (edit instanceof RemoveValue remove) {
            path = remove.path();
            value = null;
            replacement = removeEntry(text, path);
        } else {
            SetValue set = (SetValue) edit;
            path = set.path();
            value = set.value();
            replacement = setEntry(text, set, writer, eol);
        }
        List<String> originalLines = splitLines(text);
        String problem = BukkitYamlValueWriter.checkEdit(text, replacement, path, value,
                prefix -> locate(originalLines, prefix) != null);
        if (problem != null) {
            throw new Refused(problem);
        }
        return replacement;
    }

    private static String setEntry(String text, SetValue set, ValueWriter writer, String eol) {
        List<String> path = set.path();
        String key = path.get(path.size() - 1);
        List<String> parents = path.subList(0, path.size() - 1);
        String prepared = ensureParents(text, parents, eol);
        List<String> lines = splitLines(prepared);
        int[] parentRange = parents.isEmpty() ? fileRange(lines) : locate(lines, parents);
        if (parentRange == null) {
            throw new Refused("no section to write " + key + " into");
        }
        if (!parents.isEmpty() && !isBlockKey(lines.get(parentRange[0]))) {
            throw new Refused("section " + String.join(".", parents) + " is not written as a block");
        }
        String block = writer.block(key, set.value(), (parentRange[2] + 2));
        if (block == null || block.isBlank()) {
            throw new Refused("nothing was written for " + key);
        }
        block = block.replace("\r\n", "\n").replace("\n", eol);
        if (!block.endsWith(eol)) {
            block = block + eol;
        }
        int[] existing = locateIn(lines, parentRange, key);
        if (existing == null) {
            return spliceIn(lines, parentRange[1], block, eol);
        }
        return splice(lines, existing[0], existing[1], block);
    }

    private static String removeEntry(String text, List<String> path) {
        List<String> lines = splitLines(text);
        int[] found = locate(lines, path);
        if (found == null) {
            return text;
        }
        int depth = found[2];
        int from = found[0];
        // A comment block directly above the entry belongs to it only when no other entry of the same section
        // sits above it and none follows: anything else makes it a heading for the section, which stays.
        while (from - 1 >= 0 && isComment(lines.get(from - 1)) && indentOf(lines.get(from - 1)) == depth) {
            from--;
        }
        if (from != found[0] && commentsShared(lines, from, found[1], depth)) {
            from = found[0];
        }
        return splice(lines, from, found[1], "");
    }

    private static boolean commentsShared(List<String> lines, int commentFrom, int entryEnd, int depth) {
        for (int index = entryEnd; index < lines.size(); index++) {
            String key = keyOf(lines.get(index));
            if (key == null) {
                continue;
            }
            if (indentOf(lines.get(index)) <= depth) {
                return true;
            }
        }
        int above = commentFrom - 1;
        while (above >= 0 && lines.get(above).isBlank()) {
            above--;
        }
        if (above < 0) {
            return false;
        }
        return keyOf(lines.get(above)) != null && indentOf(lines.get(above)) >= depth;
    }

    /** Creates the section path when it is absent, appending each missing key at the end of its parent. */
    private static String ensureParents(String text, List<String> parents, String eol) {
        String current = text;
        for (int size = 1; size <= parents.size(); size++) {
            List<String> prefix = parents.subList(0, size);
            List<String> lines = splitLines(current);
            if (locate(lines, prefix) != null) {
                continue;
            }
            List<String> above = prefix.subList(0, size - 1);
            String key = prefix.get(size - 1);
            int[] range = above.isEmpty() ? fileRange(lines) : locate(lines, above);
            if (range == null) {
                throw new Refused("no section to write " + String.join(".", above) + " into");
            }
            if (!above.isEmpty() && !isBlockKey(lines.get(range[0]))) {
                throw new Refused("section " + String.join(".", above) + " is not written as a block");
            }
            String renderedKey = PLAIN_KEY.matcher(key).matches() ? key : "'" + key.replace("'", "''") + "'";
            current = spliceIn(lines, range[1], indent(range[2] + 2) + renderedKey + ":" + eol, eol);
        }
        return current;
    }

    private static String unsupportedShape(String text) {
        for (String line : splitLines(text)) {
            String body = line.strip();
            if (body.isEmpty() || body.startsWith("#")) {
                continue;
            }
            if (indentOf(line) == 0 && DOCUMENT_MARKER.matcher(body).matches()) {
                return "the file holds more than one YAML document";
            }
            if (body.equals("?") || body.startsWith("? ") || body.startsWith("%")) {
                return "the file uses an explicit mapping key or YAML directive";
            }
            String value = valueOf(line);
            if (value != null && BLOCK_SCALAR.matcher(value).matches()) {
                return "the file uses a block scalar";
            }
        }
        return null;
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = parent != null
                ? Files.createTempFile(parent, target.getFileName().toString(), ".tmp")
                : Files.createTempFile(target.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException atomicUnsupported) {
                // Only a filesystem without atomic moves may take the non-atomic path; a disk-full or permission
                // failure has to surface instead of silently losing the move's all-or-nothing guarantee.
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(temp);
            throw failure;
        }
    }

    // ---------------------------------------------------------------- text handling

    private static String splice(List<String> lines, int from, int to, String replacement) {
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < from; index++) {
            out.append(lines.get(index));
        }
        out.append(replacement);
        for (int index = to; index < lines.size(); index++) {
            out.append(lines.get(index));
        }
        return out.toString();
    }

    /** Inserts a block at a line boundary, ending the previous line first when it had no line ending. */
    private static String spliceIn(List<String> lines, int at, String block, String eol) {
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < at; index++) {
            out.append(lines.get(index));
        }
        if (at > 0 && !endsWithLineBreak(lines.get(at - 1))) {
            out.append(eol);
        }
        out.append(block);
        for (int index = at; index < lines.size(); index++) {
            out.append(lines.get(index));
        }
        return out.toString();
    }

    private static int[] locate(List<String> lines, List<String> path) {
        int[] range = fileRange(lines);
        for (String name : path) {
            range = locateIn(lines, range, name);
            if (range == null) {
                return null;
            }
        }
        return range;
    }

    private static int[] locateIn(List<String> lines, int[] range, String key) {
        int depth = range[2] + 2;
        int start = -1;
        for (int index = range[0] + 1; index < range[1]; index++) {
            if (indentOf(lines.get(index)) == depth && key.equals(keyOf(lines.get(index)))) {
                if (start >= 0) {
                    throw new Refused("duplicate YAML key: " + key);
                }
                start = index;
            }
        }
        return start < 0 ? null : new int[]{start, blockEnd(lines, start, depth), depth};
    }

    private static int blockEnd(List<String> lines, int start, int depth) {
        int end = lines.size();
        for (int index = start + 1; index < lines.size(); index++) {
            String body = lines.get(index).strip();
            int indent = indentOf(lines.get(index));
            if (body.isEmpty() || body.startsWith("#") || (indent == depth && isSequenceEntry(body))) {
                continue;
            }
            if (indent <= depth) {
                end = index;
                break;
            }
        }
        // A comment block directly above the next key is a heading for that key, not part of this entry: an
        // edit of this entry must not swallow it, and removing this entry must not take it along.
        int cut = end;
        while (cut - 1 > start && isComment(lines.get(cut - 1)) && indentOf(lines.get(cut - 1)) == depth) {
            cut--;
        }
        return cut;
    }

    private static int[] fileRange(List<String> lines) {
        return new int[]{-1, lines.size(), -2};
    }

    private static List<String> splitLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '\n') {
                lines.add(text.substring(start, index + 1));
                start = index + 1;
            }
        }
        if (start < text.length()) {
            lines.add(text.substring(start));
        }
        return lines;
    }

    private static String eolOf(String text) {
        int newline = text.indexOf('\n');
        if (newline > 0 && text.charAt(newline - 1) == '\r') {
            return "\r\n";
        }
        return "\n";
    }

    private static boolean endsWithLineBreak(String line) {
        return line.endsWith("\n");
    }

    private static int indentOf(String line) {
        int indent = 0;
        while (indent < line.length() && line.charAt(indent) == ' ') {
            indent++;
        }
        return indent;
    }

    private static boolean isComment(String line) {
        return line.stripLeading().startsWith("#");
    }

    /** The key of a block mapping line, or null for blank lines, comments, sequence entries and inline values. */
    private static String keyOf(String line) {
        Matcher match = KEY_LINE.matcher(line.strip());
        if (!match.matches()) return null;
        String key = match.group(1);
        return key.startsWith("'") || key.startsWith("\"") ? key.substring(1, key.length() - 1) : key;
    }

    private static boolean isSequenceEntry(String body) {
        return body.equals("-") || body.startsWith("- ") || body.startsWith("-\t");
    }

    private static String valueOf(String line) {
        Matcher match = KEY_LINE.matcher(line.strip());
        if (!match.matches()) return null;
        String value = match.group(2).strip();
        if (value.startsWith("#")) {
            // The line carries only a comment after the colon, so the key opens a block.
            return "";
        }
        int comment = value.indexOf(" #");
        if (comment >= 0) {
            value = value.substring(0, comment).strip();
        }
        return value;
    }

    private static boolean isBlockKey(String line) {
        return keyOf(line) != null && "".equals(valueOf(line));
    }

    private static String indent(int depth) {
        return " ".repeat(Math.max(0, depth));
    }

    /** Thrown for a file the locator refuses to touch; its message is the reason the caller reports. */
    private static final class Refused extends RuntimeException {

        private Refused(String reason) {
            super(reason);
        }
    }
}
