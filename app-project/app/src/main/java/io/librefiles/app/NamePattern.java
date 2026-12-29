package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Filename patterns only. Keep cost bounded even when a user supplies a regex. */
final class NamePattern {
    private final Pattern regex;
    private final String mask;

    NamePattern(String value, boolean regular, boolean insensitive) {
        if (value.isEmpty() || value.length() > 128) throw new IllegalArgumentException("Pattern length");
        if (regular) {
            checkRegex(value);
            regex = Pattern.compile(value, insensitive ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
            mask = null;
        } else {
            regex = null;
            mask = value.toLowerCase(Locale.ROOT);
        }
    }

    private static void checkRegex(String input) {
        int repeats = 0;
        boolean escaped = false;
        boolean bracket = false;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (escaped) {
                if (ch >= '1' && ch <= '9') throw new IllegalArgumentException("Backreferences");
                escaped = false;
            } else if (ch == '\\') {
                escaped = true;
            } else if (ch == '[') {
                bracket = true;
            } else if (ch == ']') {
                bracket = false;
            } else if (!bracket) {
                if (ch == '|' || ch == '{' || ch == '}' || ch == '(' && input.startsWith("(?", i)) {
                    throw new IllegalArgumentException("Unsupported group or repetition");
                }
                if (ch == '*' || ch == '+' || ch == '?') {
                    if (++repeats > 2 || i == 0 || ")*+?".indexOf(input.charAt(i - 1)) >= 0) {
                        throw new IllegalArgumentException("Use simple filename patterns.");
                    }
                }
            }
        }
    }

    boolean matches(String name) {
        if (regex != null) return regex.matcher(name).matches();
        String value = name.toLowerCase(Locale.ROOT);
        int i = 0;
        int j = 0;
        int star = -1;
        int retry = 0;
        while (i < value.length()) {
            if (j < mask.length() && mask.charAt(j) == '*') {
                star = j++;
                retry = i;
            } else if (j < mask.length() && (mask.charAt(j) == '?' || mask.charAt(j) == value.charAt(i))) {
                i++;
                j++;
            } else if (star >= 0) {
                i = ++retry;
                j = star + 1;
            } else {
                return false;
            }
        }
        while (j < mask.length() && mask.charAt(j) == '*') j++;
        return j == mask.length();
    }

    Set<String> select(List<FileEntry> visible, SafeArchive.Progress progress) throws IOException {
        Set<String> paths = new LinkedHashSet<>();
        for (FileEntry entry : visible) {
            progress.check();
            if (PaneTransfer.isLocal(entry.path) && !entry.isSymlink && !FileSafety.sidecar(entry.name)
                    && !FileSafety.inTrash(entry.path) && matches(entry.name)) {
                paths.add(entry.path);
            }
        }
        return paths;
    }

    List<File> rename(List<String> paths, String replacement) throws IOException {
        if (regex == null || replacement.length() > 255) throw new IllegalArgumentException("Invalid replacement");
        List<File> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String path : paths) {
            File source = FileSafety.checked(new File(path));
            String name = regex.matcher(source.getName()).replaceAll(replacement);
            if (!FolderPath.validName(name) || FileSafety.sidecar(name) || name.length() > 255) {
                throw new IOException("Invalid or reserved target name.");
            }
            File target = FileSafety.checked(new File(source.getParentFile(), name));
            if (!seen.add(target.getPath().toLowerCase(Locale.ROOT))
                    || !target.equals(source) && Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Name conflict: " + name);
            }
            results.add(target);
        }
        return results;
    }
}
