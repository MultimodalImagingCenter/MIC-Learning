package fr.curie.miclearning.tools.tiling;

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

    public void reset() {
        useTiling = false;
        tileWidth = -1;
        tileHeight = -1;
        overlap = 0.0;
        mergeIoSThreshold = 0.5;
        defaultTileSize = true;
    }

    public void setWidthAndHeight(int width, int height) {
        this.tileWidth = width;
        this.tileHeight = height;
    }

}
