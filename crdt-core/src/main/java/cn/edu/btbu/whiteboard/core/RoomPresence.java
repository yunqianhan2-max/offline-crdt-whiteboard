package cn.edu.btbu.whiteboard.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Ephemeral room traffic, separate from durable CRDT updates. */
public final class RoomPresence {
    public static final int POINT_LIMIT = 96;
    public static final int FRAME_LIMIT = 4096;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    public final String id, nickname, pageId, selectedId;
    public final int avatar, inkColor;
    public final float x, y, inkWidth;
    public final List<InkPoint> points;

    public RoomPresence(String id, String nickname, int avatar, String pageId, float x, float y,
                        String selectedId, int inkColor, float inkWidth, List<InkPoint> points) {
        this.id = BoardIds.uuid(id, "presenceId");
        if (nickname == null || nickname.trim().isEmpty() || nickname.length() > 24
                || nickname.chars().anyMatch(Character::isISOControl) || avatar < 0 || avatar >= 8) {
            throw new IllegalArgumentException("Invalid collaborator profile");
        }
        this.nickname = nickname.trim();
        this.avatar = avatar;
        this.pageId = Long.toString(roomNumber(pageId));
        if (!(x == -1 && y == -1) && (!coordinate(x) || !coordinate(y))) {
            throw new IllegalArgumentException("Invalid cursor position");
        }
        this.x = x;
        this.y = y;
        this.selectedId = selectedId == null ? null : BoardIds.uuid(selectedId, "selectedId");
        if (points.size() > POINT_LIMIT || !Float.isFinite(inkWidth) || inkWidth <= 0 || inkWidth > 200) {
            throw new IllegalArgumentException("Invalid ink preview");
        }
        this.inkColor = inkColor;
        this.inkWidth = inkWidth;
        this.points = Collections.unmodifiableList(new ArrayList<>(points));
    }

    private static boolean coordinate(float value) {
        return Float.isFinite(value) && value >= 0 && value <= InkPoint.CANVAS_SIZE;
    }

    public static long roomNumber(String id) {
        long value = Long.parseLong(id);
        if (value <= 0 || !Long.toString(value).equals(id)) throw new IllegalArgumentException("Invalid room");
        return value;
    }

    public static RoomPresence decode(String text) {
        if (text == null || text.length() > FRAME_LIMIT) throw new IllegalArgumentException("Invalid presence frame");
        try {
            JsonObject json = JSON.fromJson(text, JsonObject.class);
            if (json == null || json.get("version").getAsInt() != 1) throw new IllegalArgumentException("Version");
            List<InkPoint> points = new ArrayList<>();
            JsonArray path = json.getAsJsonArray("points");
            if (path.size() > POINT_LIMIT) throw new IllegalArgumentException("Too many preview points");
            for (JsonElement value : path) {
                JsonArray point = value.getAsJsonArray();
                if (point.size() != 2) throw new IllegalArgumentException("Invalid point");
                points.add(new InkPoint(point.get(0).getAsInt(), point.get(1).getAsInt()));
            }
            return new RoomPresence(json.get("id").getAsString(), json.get("nickname").getAsString(),
                    json.get("avatar").getAsInt(), json.get("page").getAsString(),
                    json.get("x").getAsFloat(), json.get("y").getAsFloat(),
                    json.has("selected") ? json.get("selected").getAsString() : null,
                    json.get("color").getAsInt(), json.get("width").getAsFloat(), points);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid presence frame", invalid);
        }
    }

    public String encode() {
        JsonObject json = new JsonObject();
        json.addProperty("version", 1);
        json.addProperty("id", id);
        json.addProperty("nickname", nickname);
        json.addProperty("avatar", avatar);
        json.addProperty("page", pageId);
        json.addProperty("x", x);
        json.addProperty("y", y);
        if (selectedId != null) json.addProperty("selected", selectedId);
        json.addProperty("color", inkColor);
        json.addProperty("width", inkWidth);
        JsonArray path = new JsonArray();
        for (InkPoint point : points) {
            JsonArray pair = new JsonArray();
            pair.add(point.getX());
            pair.add(point.getY());
            path.add(pair);
        }
        json.add("points", path);
        return json.toString();
    }
}
