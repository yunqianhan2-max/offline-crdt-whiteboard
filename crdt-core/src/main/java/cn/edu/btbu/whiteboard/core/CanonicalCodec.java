package cn.edu.btbu.whiteboard.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.TreeMap;

/** 房间完整状态的 v1 规范化 JSON 和小写 SHA-256。详见 docs/protocol.md。 */
public final class CanonicalCodec {
    private CanonicalCodec() {}

    public static byte[] encode(BoardState board) {
        JsonObject state = new JsonObject();
        state.addProperty("version", 1);
        state.addProperty("roomId", board.getRoomId());
        JsonArray strokes = new JsonArray();
        for (InkStroke stroke : new TreeMap<>(board.getStrokes()).values()) {
            JsonObject value = SyncMessageCodec.writeStroke(stroke);
            // float 精确扩大为 double，再取精确十进制值，避免 JVM 与 Android 的最短小数表示差异。
            value.addProperty("width", new BigDecimal((double) stroke.getWidth()).stripTrailingZeros());
            strokes.add(value);
        }
        state.add("strokes", strokes);
        state.add("tombstones", SyncMessageCodec.writeIds(board.getTombstones()));
        state.addProperty("maxSeenCounter", board.getMaxSeenCounter());
        return state.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static String sha256(BoardState board) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encode(board));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
