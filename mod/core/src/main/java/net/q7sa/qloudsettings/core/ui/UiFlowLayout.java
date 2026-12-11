package net.q7sa.qloudsettings.core.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure row-wrapping flow layout for responsive button bars across GUI scales 1–4.
 * Enforces at least {@link #MIN_GAP} pixels (8 px) horizontally and vertically between all items.
 */
public final class UiFlowLayout {
    public static final int MIN_GAP = 8;

    private UiFlowLayout() {
    }

    public record Item(String id, int width, int height) {
    }

    public record Placed(String id, int x, int y, int width, int height) {
    }

    public record Result(List<Placed> items, int totalHeight) {
        public Map<String, Placed> byId() {
            Map<String, Placed> map = new LinkedHashMap<>();
            for (Placed p : items) {
                map.put(p.id(), p);
            }
            return map;
        }
    }

    public static Result layoutRows(
            int startX,
            int startY,
            int maxWidth,
            int hGap,
            int vGap,
            List<Item> items
    ) {
        Objects.requireNonNull(items, "items");
        int effectiveHGap = Math.max(MIN_GAP, hGap);
        int effectiveVGap = Math.max(MIN_GAP, vGap);
        int clampedMaxW = Math.max(40, maxWidth);

        List<Placed> placed = new ArrayList<>();
        int curX = startX;
        int curY = startY;
        int rowHeight = 0;

        for (Item item : items) {
            int w = Math.min(Math.max(1, item.width()), clampedMaxW);
            int h = Math.max(1, item.height());
            if (curX > startX && curX + w > startX + clampedMaxW) {
                curX = startX;
                curY += rowHeight + effectiveVGap;
                rowHeight = 0;
            }
            placed.add(new Placed(item.id(), curX, curY, w, h));
            curX += w + effectiveHGap;
            rowHeight = Math.max(rowHeight, h);
        }

        int totalHeight = placed.isEmpty() ? 0 : (curY + rowHeight) - startY;
        return new Result(List.copyOf(placed), totalHeight);
    }
}
