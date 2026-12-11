package fr.curie.miclearning.tools.tiling;

import java.awt.Point;
import java.util.HashMap;
import java.util.Map;

/**
 * Options selected by user for the run
 */
public class TilingOptions {
    public boolean useTiling = false;
    public int tileWidth;
    public int tileHeight;
    public double overlap;
    public double mergeIoSThreshold;
    public boolean defaultTileSize;
    public final Map<Integer, Point> manualReferences = new HashMap<>(); // frame (1-based) -> top-left corner point ; only store the regions the user actually set

    public void reset() {
        useTiling = false;
        tileWidth = -1;
        tileHeight = -1;
        overlap = 0.0;
        mergeIoSThreshold = 0.5;
        defaultTileSize = true;
        manualReferences.clear();
    }

    public void setWidthAndHeight(int width, int height) {
        this.tileWidth = width;
        this.tileHeight = height;
    }

}
