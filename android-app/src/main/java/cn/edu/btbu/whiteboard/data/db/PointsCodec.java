package cn.edu.btbu.whiteboard.data.db;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/**
 * 点列的本地存储编解码：{@code [[x,y,pressure], ...]}。
 *
 * <p>注意用途区别：<b>这里只负责 SQLite 落盘</b>，格式稳定即可；
 * 网络上算 payloadHash 必须用 {@code crdt-core} 的 CanonicalCodec，
 * 不能用这里的字符串，否则两端摘要会对不上。</p>
 */
public final class PointsCodec {

    private PointsCodec() {
    }

    public static String encode(List<StrokePoint> points) {
        if (points == null || points.isEmpty()) {
            return "[]";
        }
        // Android 自带的 org.json 里，JSONArray.put 声明了 JSONException，这里必须显式处理。
        try {
            JSONArray rows = new JSONArray();
            for (StrokePoint point : points) {
                JSONArray row = new JSONArray();
                row.put((double) point.x());
                row.put((double) point.y());
                row.put((double) point.pressure());
                rows.put(row);
            }
            return rows.toString();
        } catch (JSONException e) {
            throw new IllegalStateException("点列编码失败: " + e.getMessage(), e);
        }
    }

    public static List<StrokePoint> decode(String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JSONArray rows = new JSONArray(json);
            List<StrokePoint> points = new ArrayList<>(rows.length());
            for (int i = 0; i < rows.length(); i++) {
                JSONArray row = rows.getJSONArray(i);
                points.add(new StrokePoint(
                        (float) row.getDouble(0),
                        (float) row.getDouble(1),
                        row.length() > 2 ? (float) row.getDouble(2) : 1.0f));
            }
            return points;
        } catch (JSONException e) {
            throw new IllegalStateException("点列 JSON 已损坏: " + e.getMessage(), e);
        }
    }
}
