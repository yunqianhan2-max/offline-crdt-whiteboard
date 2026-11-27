package cn.edu.btbu.whiteboard.server.socket;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.StrokeDrawOrder;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 服务端与已公开的 v1 JSON 样本之间的转换。 */
@Component
@Profile("!dev-echo")
class BoardProtocol {
    private static final int VERSION = 1;
    private final JsonMapper json;

    BoardProtocol(JsonMapper json) {
        this.json = json;
    }

    sealed interface ClientMessage permits Join, Update {
        long roomId();
    }

    record Join(long roomId, String deviceId) implements ClientMessage {}

    record Update(long roomId, InkDelta delta) implements ClientMessage {}

    ClientMessage read(String text) {
        JsonNode message;
        try {
            message = json.readTree(text);
        } catch (JacksonException invalidJson) {
            throw new IllegalArgumentException("Invalid JSON message", invalidJson);
        }
        if (message == null || !message.isObject() || integer(message.path("version")) != VERSION) {
            throw new IllegalArgumentException("Expected a v1 board message");
        }
        String roomId = string(message.path("roomId"));
        long numericId = Long.parseLong(roomId);
        if (numericId <= 0 || !Long.toString(numericId).equals(roomId)) {
            throw new IllegalArgumentException("Invalid roomId");
        }
        String deviceId = string(message.path("deviceId"));
        return switch (string(message.path("type"))) {
            case "JOIN" -> {
                if (!UUID.fromString(deviceId).toString().equals(deviceId)) {
                    throw new IllegalArgumentException("deviceId must be a lowercase UUID");
                }
                yield new Join(numericId, deviceId);
            }
            case "UPDATE" -> new Update(numericId, readUpdate(message, roomId, deviceId));
            default -> throw new IllegalArgumentException("Unsupported client message type");
        };
    }

    private InkDelta readUpdate(JsonNode message, String roomId, String deviceId) {
        long counter = integer(message.path("counter"));
        JsonNode body = message.path("delta");
        InkDelta delta = switch (string(body.path("kind"))) {
            case "ADD" -> InkDelta.add(roomId, readStroke(body.path("stroke")));
            case "ERASE" -> InkDelta.erase(roomId, deviceId, counter, readIds(body.path("strokeIds")));
            default -> throw new IllegalArgumentException("Unsupported delta kind");
        };
        if (!deviceId.equals(delta.getDeviceId()) || counter != delta.getCounter()
                || !string(message.path("opId")).equals(delta.getOpId())) {
            throw new IllegalArgumentException("UPDATE fields do not identify the same operation");
        }
        return delta;
    }

    private InkStroke readStroke(JsonNode stroke) {
        JsonNode width = stroke.path("width");
        if (!width.isNumber()) {
            throw new IllegalArgumentException("width must be a number");
        }
        return new InkStroke(string(stroke.path("strokeId")), string(stroke.path("deviceId")),
                integer(stroke.path("orderCounter")), integer32(stroke.path("colorArgb")),
                width.floatValue(), readPoints(stroke.path("points")));
    }

    private static List<InkPoint> readPoints(JsonNode array) {
        if (!array.isArray()) {
            throw new IllegalArgumentException("points must be an array");
        }
        List<InkPoint> points = new ArrayList<>(array.size());
        for (JsonNode pair : array) {
            if (!pair.isArray() || pair.size() != 2) {
                throw new IllegalArgumentException("Each point must be a coordinate pair");
            }
            points.add(new InkPoint(integer32(pair.get(0)), integer32(pair.get(1))));
        }
        return points;
    }

    private static int integer32(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new IllegalArgumentException("Expected a signed 32-bit integer");
        }
        return node.intValue();
    }

    private static List<String> readIds(JsonNode array) {
        if (!array.isArray()) {
            throw new IllegalArgumentException("strokeIds must be an array");
        }
        List<String> ids = new ArrayList<>(array.size());
        for (JsonNode value : array) {
            ids.add(string(value));
        }
        return ids;
    }

    private static String string(JsonNode node) {
        if (!node.isString()) {
            throw new IllegalArgumentException("Expected a JSON string");
        }
        return node.asString();
    }

    private static long integer(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new IllegalArgumentException("Expected a signed 64-bit integer");
        }
        return node.longValue();
    }

    String snapshot(BoardState board) {
        ObjectNode message = envelope("SNAPSHOT", board.getRoomId());
        ObjectNode state = message.putObject("state");
        ArrayNode strokes = state.putArray("strokes");
        board.getStrokes().values().stream().sorted(StrokeDrawOrder.INSTANCE)
                .forEach(stroke -> strokes.add(writeStroke(stroke)));
        ArrayNode tombstones = state.putArray("tombstones");
        board.getTombstones().stream().sorted().forEach(tombstones::add);
        state.put("maxSeenCounter", board.getMaxSeenCounter());
        return json.writeValueAsString(message);
    }

    /** 用已校验的内容按固定字段顺序编码，供重发比对与房间转发。 */
    String update(InkDelta update) {
        ObjectNode message = envelope("UPDATE", update.getRoomId());
        message.put("opId", update.getOpId());
        message.put("deviceId", update.getDeviceId());
        message.put("counter", update.getCounter());
        ObjectNode delta = message.putObject("delta");
        delta.put("kind", update.getKind().name());
        if (update.getKind() == InkDelta.Kind.ADD) {
            delta.set("stroke", writeStroke(update.getStroke()));
        } else {
            ArrayNode ids = delta.putArray("strokeIds");
            update.getErasedStrokeIds().stream().sorted().forEach(ids::add);
        }
        return json.writeValueAsString(message);
    }

    String ack(InkDelta update) {
        ObjectNode message = envelope("ACK", update.getRoomId());
        message.put("opId", update.getOpId());
        return json.writeValueAsString(message);
    }

    static byte[] payloadHash(String normalizedUpdate) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(normalizedUpdate.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private ObjectNode envelope(String type, String roomId) {
        return json.createObjectNode().put("version", VERSION).put("type", type).put("roomId", roomId);
    }

    private ObjectNode writeStroke(InkStroke stroke) {
        ObjectNode node = json.createObjectNode()
                .put("strokeId", stroke.getStrokeId())
                .put("deviceId", stroke.getDeviceId())
                .put("orderCounter", stroke.getOrderCounter())
                .put("colorArgb", stroke.getColorArgb())
                .put("width", stroke.getWidth());
        ArrayNode points = node.putArray("points");
        for (InkPoint point : stroke.getPoints()) {
            points.addArray().add(point.getX()).add(point.getY());
        }
        return node;
    }
}
