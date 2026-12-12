package net.q7sa.qloudsettings.core.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OptionsButtonLayoutTest {
    private static List<OptionsButtonLayout.Rect> typical26xOptionsWidgets(int screenW, int screenH) {
        int colL = screenW / 2 - 155;
        int colR = screenW / 2 + 5;
        int doneW = 200;
        int doneY = screenH - 27;
        return List.of(
                new OptionsButtonLayout.Rect(colL, 40, 150, 20),
                new OptionsButtonLayout.Rect(colR, 40, 150, 20),
                // Telemetry / online widget in top-right (causes overlap with fixed top-right placements)
                new OptionsButtonLayout.Rect(screenW - 140, 8, 130, 20),
                new OptionsButtonLayout.Rect(screenW / 2 - doneW / 2, doneY, doneW, 20)
        );
    }

    @Test
    void avoidsTopRightWidgetAndDoneButtonAcrossGuiScales1To4() {
        int[][] viewports = new int[][]{
                {1920, 1080}, // Scale 1
                {960, 540},   // Scale 2
                {640, 360},   // Scale 3
                {480, 270}    // Scale 4
        };
        for (int[] vp : viewports) {
            int w = vp[0];
            int h = vp[1];
            List<OptionsButtonLayout.Rect> existing = typical26xOptionsWidgets(w, h);
            OptionsButtonLayout.Placement placed = OptionsButtonLayout.choosePlacement(w, h, existing, 114, 72, 20);
            OptionsButtonLayout.Rect chosen = new OptionsButtonLayout.Rect(
                    placed.x(), placed.y(), placed.width(), placed.height()
            );

            assertTrue(chosen.withinScreen(w, h, 6), "Must stay within viewport " + w + "x" + h);
            assertEquals(h - 27, placed.y(), "Should align cleanly on bottom Done row for " + w + "x" + h);
            assertEquals(8, placed.x(), "Bottom-left is free across scales 1-4");
            for (OptionsButtonLayout.Rect other : existing) {
                assertFalse(chosen.intersects(other, 4), "Must never overlap existing widget on " + w + "x" + h);
            }
        }
    }

    @Test
    void fallsBackToFreeSlotAndCompactWidthWhenBottomLeftAndRightAreOccupied() {
        int w = 480;
        int h = 270;
        int doneY = h - 27;
        List<OptionsButtonLayout.Rect> crowded = List.of(
                new OptionsButtonLayout.Rect(screenCenter(w) - 100, doneY, 200, 20), // Done (x=140..340)
                new OptionsButtonLayout.Rect(8, doneY, 110, 20),                     // Mod occupying bottom-left
                new OptionsButtonLayout.Rect(w - 120, doneY, 112, 20),               // Mod occupying bottom-right
                new OptionsButtonLayout.Rect(w - 130, 6, 120, 20)                    // Widget occupying top-right
        );

        OptionsButtonLayout.Placement placed = OptionsButtonLayout.choosePlacement(w, h, crowded, 114, 72, 20);
        OptionsButtonLayout.Rect chosen = new OptionsButtonLayout.Rect(
                placed.x(), placed.y(), placed.width(), placed.height()
        );
        assertEquals(6, placed.y());
        assertEquals(8, placed.x());
        for (OptionsButtonLayout.Rect other : crowded) {
            assertFalse(chosen.intersects(other, 4));
        }

        // Now test compact width fallback on bottom row when Done leaves < 114px but >= 72px on the left
        List<OptionsButtonLayout.Rect> tightBottom = List.of(
                new OptionsButtonLayout.Rect(102, doneY, 220, 20) // leaves x=8..94 free (86px -> fits 72px compact!)
        );
        OptionsButtonLayout.Placement compact = OptionsButtonLayout.choosePlacement(420, h, tightBottom, 114, 72, 20);
        assertTrue(compact.compact());
        assertEquals(72, compact.width());
        assertEquals(doneY, compact.y());
        assertFalse(new OptionsButtonLayout.Rect(compact.x(), compact.y(), compact.width(), compact.height())
                .intersects(tightBottom.get(0), 4));
    }

    @Test
    void qloudPlusPushPullGroupFitsWithoutOverlapAcrossGuiScales1To4() {
        // "Qloud Settings..." (114 / compact 60) + [8 gap + 20 Push] + [8 gap + 20 Pull], placed as one group.
        int actionsW = 2 * (8 + 20);
        int[][] viewports = new int[][]{{1920, 1080}, {960, 540}, {640, 360}, {480, 270}};
        for (int[] vp : viewports) {
            int w = vp[0];
            int h = vp[1];
            List<OptionsButtonLayout.Rect> existing = typical26xOptionsWidgets(w, h);
            OptionsButtonLayout.Placement placed = OptionsButtonLayout.choosePlacement(
                    w, h, existing, 114 + actionsW, 60 + actionsW, 20);
            int mainW = placed.width() - actionsW;
            OptionsButtonLayout.Rect main = new OptionsButtonLayout.Rect(placed.x(), placed.y(), mainW, 20);
            OptionsButtonLayout.Rect push = new OptionsButtonLayout.Rect(placed.x() + mainW + 8, placed.y(), 20, 20);
            OptionsButtonLayout.Rect pull = new OptionsButtonLayout.Rect(push.x() + 20 + 8, placed.y(), 20, 20);
            List<OptionsButtonLayout.Rect> ours = List.of(main, push, pull);

            assertEquals(h - 27, placed.y(), "Group stays on the Done row for " + w + "x" + h);
            assertTrue(pull.withinScreen(w, h, 6), "Pull button inside viewport " + w + "x" + h);
            assertFalse(main.intersects(push, 7), "At least 8 px between Qloud and Push");
            assertFalse(push.intersects(pull, 7), "At least 8 px between Push and Pull");
            for (OptionsButtonLayout.Rect mine : ours) {
                for (OptionsButtonLayout.Rect other : existing) {
                    assertFalse(mine.intersects(other, 4), "Qloud group overlaps a widget on " + w + "x" + h);
                }
            }
        }
    }

    private static int screenCenter(int w) {
        return w / 2;
    }
}