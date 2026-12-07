package fr.curie.miclearning.tools.tiling;

import java.util.ArrayList;
import java.util.List;

public class TilingUtils {

    private TilingUtils() {}

    /**
     * Computes a grid of overlapping tiles covering the whole image.
     * All tiles have the same size: the last tile of each row/column is shifted back inside the image.
     * If the image is smaller than the tile, a single tile covering the whole image is returned.
     *
     * @param imageWidth  width of the image (pixels)
     * @param imageHeight height of the image (pixels)
     * @param tileWidth   requested tile width (pixels), clamped to the image width
     * @param tileHeight  requested tile height (pixels), clamped to the image height
     * @param overlap     proportion of overlap between tiles (0<=overlap<=0.99)
     * @return the list of tiles (offset + dimensions, in pixels)
     */
    public static List<Tile> computeTiles(int imageWidth, int imageHeight, int tileWidth, int tileHeight, double overlap) {
        int clampedTileWidth = Math.max(1, Math.min(tileWidth, imageWidth));
        int clampedTileHeight = Math.max(1, Math.min(tileHeight, imageHeight));
        double clampedOverlap = Math.max(0.0, Math.min(overlap, 0.99));

        int x_step = Math.max(1, (int) Math.floor(clampedTileWidth * (1 - clampedOverlap)));
        int y_step = Math.max(1, (int) Math.floor(clampedTileHeight * (1 - clampedOverlap)));
        int x_max = Math.max(0, imageWidth - clampedTileWidth);
        int y_max = Math.max(0, imageHeight - clampedTileHeight);

        List<Tile> tiles = new ArrayList<>();
        for (int y = 0; y < y_max + y_step; y += y_step) {
            for (int x = 0; x < x_max + x_step; x += x_step) {
                tiles.add(new Tile(Math.min(x, x_max), Math.min(y, y_max), clampedTileWidth, clampedTileHeight));
            }
        }
        return tiles;
    }
}