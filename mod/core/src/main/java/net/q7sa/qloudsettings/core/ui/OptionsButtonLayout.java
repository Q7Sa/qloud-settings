package net.q7sa.qloudsettings.core.ui;

import java.util.List;
import java.util.Objects;

/**
 * Pure placement solver for the Qloud Settings button injected onto Minecraft's OptionsScreen.
 * Inspects existing widgets on the screen so resizing never causes overlaps across GUI scales 1–4.
 */
public final class OptionsButtonLayout {
    private static final int EDGE_MARGIN = 6;
    private static final int WIDGET_PADDING = 6;

    private OptionsButtonLayout() {
    }

    public record Rect(int x, int y, int width, int height) {
        public boolean intersects(Rect other, int padding) {
            return x < other.x + other.width + padding
                    && x + width + padding > other.x
                    && y < other.y + other.height + padding
                    && y + height + padding > other.y;
        }

        public boolean withinScreen(int screenWidth, int screenHeight, int margin) {
            return x >= margin
                    && y >= margin
                    && x + width <= screenWidth - margin
                    && y + height <= screenHeight - margin;
        }
    }

    public record Placement(int x, int y, int width, int height, boolean compact) {
    }

    public static Placement choosePlacement(
            int screenWidth,
            int screenHeight,
            List<Rect> existingWidgets,
            int fullWidth,
            int compactWidth,
            int buttonHeight
    ) {
        Objects.requireNonNull(existingWidgets, "existingWidgets");
        Rect doneRect = findDoneButton(screenWidth, screenHeight, existingWidgets);
        int bottomRowY = doneRect != null ? doneRect.y() : Math.max(EDGE_MARGIN, screenHeight - buttonHeight - 7);

        // Pass 1: keep button cleanly on the bottom footer row whenever possible (fullWidth first, then compactWidth)
        int[] widths = new int[]{fullWidth, compactWidth};
        for (int w : widths) {
            boolean compact = (w == compactWidth);
            List<int[]> bottomCandidates = List.of(
                    new int[]{8, bottomRowY},
                    doneRect != null ? new int[]{doneRect.x() - w - 8, bottomRowY} : new int[]{-1, -1},
                    new int[]{screenWidth - w - 8, bottomRowY},
                    doneRect != null ? new int[]{doneRect.x() + doneRect.width() + 8, bottomRowY} : new int[]{-1, -1}
            );
            for (int[] pos : bottomCandidates) {
                if (pos[0] < 0 || pos[1] < 0) {
                    continue;
                }
                Rect candidate = new Rect(pos[0], pos[1], w, buttonHeight);
                if (isFree(candidate, screenWidth, screenHeight, existingWidgets)) {
                    return new Placement(candidate.x(), candidate.y(), candidate.width(), candidate.height(), compact);
                }
            }
        }

        // Pass 2: if bottom row is completely full, try top-left / top-right corners
        for (int w : widths) {
            boolean compact = (w == compactWidth);
            List<int[]> topCandidates = List.of(
                    new int[]{8, 6},
                    new int[]{screenWidth - w - 8, 6}
            );
            for (int[] pos : topCandidates) {
                if (pos[0] < 0 || pos[1] < 0) {
                    continue;
                }
                Rect candidate = new Rect(pos[0], pos[1], w, buttonHeight);
                if (isFree(candidate, screenWidth, screenHeight, existingWidgets)) {
                    return new Placement(candidate.x(), candidate.y(), candidate.width(), candidate.height(), compact);
                }
            }
        }

        // Pass 2: scan edge rows (bottom row, top row, second-from-bottom row) with compact width
        int[] scanY = new int[]{
                bottomRowY,
                6,
                Math.max(EDGE_MARGIN, bottomRowY - buttonHeight - 6)
        };
        for (int y : scanY) {
            for (int x = EDGE_MARGIN; x + compactWidth <= screenWidth - EDGE_MARGIN; x += 8) {
                Rect candidate = new Rect(x, y, compactWidth, buttonHeight);
                if (isFree(candidate, screenWidth, screenHeight, existingWidgets)) {
                    return new Placement(candidate.x(), candidate.y(), candidate.width(), candidate.height(), true);
                }
            }
        }

        return new Placement(8, bottomRowY, compactWidth, buttonHeight, true);
    }

    private static Rect findDoneButton(int screenWidth, int screenHeight, List<Rect> widgets) {
        Rect best = null;
        int center = screenWidth / 2;
        for (Rect r : widgets) {
            if (r.y() < screenHeight - 44) {
                continue;
            }
            int mid = r.x() + r.width() / 2;
            if (Math.abs(mid - center) <= 40 && (best == null || r.width() > best.width())) {
                best = r;
            }
        }
        return best;
    }

    private static boolean isFree(Rect candidate, int screenWidth, int screenHeight, List<Rect> existing) {
        if (!candidate.withinScreen(screenWidth, screenHeight, EDGE_MARGIN)) {
            return false;
        }
        for (Rect other : existing) {
            if (candidate.intersects(other, WIDGET_PADDING)) {
                return false;
            }
        }
        return true;
    }
}