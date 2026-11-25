package cn.edu.btbu.whiteboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import org.junit.Test;

import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

public class StrokeHitTestTest {
    @Test
    public void tapHitsDotAtCombinedRadius() {
        Stroke dot = stroke("dot", 4, point(100, 100));
        assertEquals(Collections.singleton("dot"), StrokeHitTest.hitIds(
                Collections.singletonList(dot), path(point(112, 100)), 10));
        assertTrue(StrokeHitTest.hitIds(
                Collections.singletonList(dot), path(point(113, 100)), 10).isEmpty());
    }

    @Test
    public void sweepHitsEveryCrossingAndKeepsUnrelatedStroke() {
        Stroke first = stroke("first", 4, point(100, 100), point(500, 100));
        Stroke second = stroke("second", 4, point(100, 300), point(500, 300));
        Stroke untouched = stroke("untouched", 4, point(100, 570), point(500, 570));

        assertEquals(new HashSet<>(Arrays.asList("first", "second")),
                StrokeHitTest.hitIds(Arrays.asList(first, second, untouched),
                        path(point(300, 40), point(300, 500)), 10));
    }

    @Test
    public void tapTestsDistanceToTheEndOfTheFiniteSegment() {
        Stroke line = stroke("line", 4, point(100, 100), point(200, 100));
        assertEquals(Collections.singleton("line"), StrokeHitTest.hitIds(
                Collections.singletonList(line), path(point(206, 107)), 8));
        assertTrue(StrokeHitTest.hitIds(
                Collections.singletonList(line), path(point(208, 108)), 8).isEmpty());
    }

    @Test
    public void parallelPathsUseInkWidthAndEachIdAppearsOnce() {
        Stroke thin = stroke("thin", 4, point(100, 100), point(200, 100), point(300, 100));
        Stroke thick = stroke("thick", 20, point(100, 100), point(200, 100), point(300, 100));

        assertEquals(Collections.singleton("thick"),
                StrokeHitTest.hitIds(Arrays.asList(thin, thick),
                        path(point(120, 115), point(280, 115), point(120, 115)), 8));
    }

    @Test
    public void collinearOverlapCountsButEmptyTrailDoesNot() {
        Stroke line = stroke("line", 4, point(200, 50), point(200, 100));
        List<Stroke> strokes = Collections.singletonList(line);
        assertEquals(Collections.singleton("line"), StrokeHitTest.hitIds(
                strokes, path(point(200, 45), point(200, 55)), 8));
        assertTrue(StrokeHitTest.hitIds(strokes, Collections.emptyList(), 8).isEmpty());
    }

    private static Stroke stroke(String id, float width, StrokePoint... points) {
        return new Stroke(id, "device", 1, Stroke.DEFAULT_COLOR, width, path(points));
    }

    private static StrokePoint point(float x, float y) {
        return new StrokePoint(x, y);
    }

    private static List<StrokePoint> path(StrokePoint... points) {
        return Arrays.asList(points);
    }
}
