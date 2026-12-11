package net.q7sa.qloudsettings.core.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UiFlowLayoutTest {
    @Test
    void wrapsRowsWithMinimumEightPixelGapsAndNoOverlapsAtScale4() {
        List<UiFlowLayout.Item> items = List.of(
                new UiFlowLayout.Item("sync", 92, 20),
                new UiFlowLayout.Item("mode", 128, 20),
                new UiFlowLayout.Item("undo", 104, 20),
                new UiFlowLayout.Item("support", 96, 20)
        );

        // Scale 4 compact panel width (360 px): must wrap cleanly into 2 rows with >= 8 px gaps
        UiFlowLayout.Result res = UiFlowLayout.layoutRows(20, 40, 360, 4, 4, items);
        assertEquals(4, res.items().size());
        assertEquals(20 + 20 + 8, res.totalHeight());

        List<UiFlowLayout.Placed> p = res.items();
        // Verify row placement and 8px clamping
        assertEquals(40, p.get(0).y());
        assertEquals(40, p.get(1).y());
        assertEquals(40, p.get(2).y());
        assertEquals(40 + 20 + 8, p.get(3).y());

        for (int i = 0; i < p.size(); i++) {
            UiFlowLayout.Placed a = p.get(i);
            assertTrue(a.x() >= 20 && a.x() + a.width() <= 20 + 360);
            for (int j = i + 1; j < p.size(); j++) {
                UiFlowLayout.Placed b = p.get(j);
                boolean separatedX = (a.x() + a.width() + 8 <= b.x()) || (b.x() + b.width() + 8 <= a.x());
                boolean separatedY = (a.y() + a.height() + 8 <= b.y()) || (b.y() + b.height() + 8 <= a.y());
                assertTrue(separatedX || separatedY, "Controls " + a.id() + " and " + b.id() + " must be >= 8px apart");
            }
        }
    }
}
