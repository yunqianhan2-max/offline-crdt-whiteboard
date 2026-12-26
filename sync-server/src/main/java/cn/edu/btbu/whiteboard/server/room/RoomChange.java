package cn.edu.btbu.whiteboard.server.room;

/** A committed change that other room participants can fetch through REST. */
public record RoomChange(long room, Kind kind) {
    public enum Kind { OBJECTS_CHANGED, PAGES_CHANGED, ROOM_META_CHANGED, VISITS_CHANGED }
}
