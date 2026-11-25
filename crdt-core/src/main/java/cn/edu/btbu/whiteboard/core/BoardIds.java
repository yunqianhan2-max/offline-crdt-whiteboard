package cn.edu.btbu.whiteboard.core;

import java.util.regex.Pattern;

final class BoardIds {
    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private BoardIds() {
    }

    static String uuid(String value, String field) {
        if (value == null || !UUID_TEXT.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must be a lowercase UUID");
        }
        return value;
    }

    static String room(String value) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("roomId must contain a room identifier");
        }
        return value;
    }
}
