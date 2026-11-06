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
     * @param overlap     proportion of the tile overlapping with the next tile, in [0, 1[
     * @return the list of tiles (offset + dimensions, in pixels)
     */
    public static List<TileParameter> computeTiles(int imageWidth, int imageHeight, int tileWidth, int tileHeight, double overlap) {
        int tile_width = Math.max(1, Math.min(tileWidth, imageWidth));
        int tile_height = Math.max(1, Math.min(tileHeight, imageHeight));
        double clampedOverlap = Math.max(0.0, Math.min(overlap, 0.99));

        int x_step = Math.max(1, (int) Math.floor(tile_width * (1 - clampedOverlap)));
        int y_step = Math.max(1, (int) Math.floor(tile_height * (1 - clampedOverlap)));
        int x_max = Math.max(0, imageWidth - tile_width);
        int y_max = Math.max(0, imageHeight - tile_height);

        List<TileParameter> tiles = new ArrayList<>();
        for (int y = 0; y < y_max + y_step; y += y_step) {
            for (int x = 0; x < x_max + x_step; x += x_step) {
                tiles.add(new TileParameter(Math.min(x, x_max), Math.min(y, y_max), tile_width, tile_height));
            }
        }
        return tiles;
    }
}