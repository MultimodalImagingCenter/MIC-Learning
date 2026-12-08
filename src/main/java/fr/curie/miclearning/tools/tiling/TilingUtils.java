package fr.curie.miclearning.tools.tiling;

import java.awt.Point;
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

    /**
     * Reference tile on which the visual exemplars are encoded: the tile fully containing the most ROIs,
     * if 2 tiles have the same number of ROI, the one with the largest total intersection area
     *
     * @param rois  exemplar ROIs on one frame: [x, y, w, h] boxes and/or [x, y] points (pixels)
     * @param tiles tiles of the frame, must not be empty
     * @return the reference tile (the first tile if there is no ROI or a single tile)
     * @throws IllegalArgumentException if {@code tiles} is empty
     */
    public static Tile chooseReferenceTile(List<double[]> rois, List<Tile> tiles) {
        if (tiles.isEmpty()) {
            throw new IllegalArgumentException("tiles must not be empty");
        }
        if (rois.isEmpty() || tiles.size() == 1) {
            return tiles.get(0);
        }
        Tile bestTile = tiles.get(0);
        int bestCount = -1;
        double bestArea = -1;
        for (Tile tile : tiles) {
            int count = 0;
            double area = 0;
            for (double[] roi : rois) {
                if (isInside(roi, tile)) count++;
                area += intersectionArea(roi, tile);
            }
            if (count > bestCount || (count == bestCount && area > bestArea)) {
                bestCount = count;
                bestArea = area;
                bestTile = tile;
            }
        }
        return bestTile;
    }

    /**
     * Whether a ROI lies fully inside a tile.
     *
     * @param roi  [x, y, w, h] box or [x, y] point (pixels)
     * @param tile the tile
     * @return true if the ROI is fully inside the tile, false otherwise
     */
    private static boolean isInside(double[] roi, Tile tile) {
        int tx = tile.x_offset;
        int ty = tile.y_offset;
        int tw = tile.tile_width;
        int th = tile.tile_height;
        if (roi.length == 4) {
            double x = roi[0];
            double y = roi[1];
            double w = roi[2];
            double h = roi[3];
            return (x >= tx) && (y >= ty) && (x + w <= tx + tw) && (y + h <= ty + th);
        } else if (roi.length == 2) {
            double x = roi[0];
            double y = roi[1];
            return (tx <= x) && (x < tx + tw) && (ty <= y) && (y < ty + th);
        }
        return false;
    }

    /**
     * Area of the intersection between a ROI and a tile.
     * A point counts as an area of 1 if it is inside the tile, 0 otherwise.
     *
     * @param roi  [x, y, w, h] box or [x, y] point (pixels)
     * @param tile the tile
     * @return the intersection area (pixels²), 0 if they do not overlap
     */
    private static double intersectionArea(double[] roi, Tile tile) {
        if (roi.length == 4) {
            int tx = tile.x_offset;
            int ty = tile.y_offset;
            int tw = tile.tile_width;
            int th = tile.tile_height;
            double x = roi[0];
            double y = roi[1];
            double w = roi[2];
            double h = roi[3];
            double iw = Math.min(x + w, tx + tw) - Math.max(x, tx);
            double ih = Math.min(y + h, ty + th) - Math.max(y, ty);
            return Math.max(0, iw) * Math.max(0, ih);
        } else if (roi.length == 2) {
            return isInside(roi, tile) ? 1.0 : 0.0;
        }
        return 0.0;
    }

    /**
     * Reference region chosen by the user: a tile-sized region at {@code topLeft}, kept fully inside the image.
     *
     * @param topLeft     top-left corner chosen by the user (pixels)
     * @param tileWidth   tile width (pixels)
     * @param tileHeight  tile height (pixels)
     * @param imageWidth  image width (pixels)
     * @param imageHeight image height (pixels)
     * @return the region, with its size clamped to the image and its position shifted back inside the image
     */
    public static Tile manualReferenceTile(Point topLeft, int tileWidth, int tileHeight, int imageWidth, int imageHeight) {
        int width = Math.min(tileWidth, imageWidth);
        int height = Math.min(tileHeight, imageHeight);
        int x = Math.max(0, Math.min(imageWidth - width, topLeft.x));
        int y = Math.max(0, Math.min(imageHeight - height, topLeft.y));
        return new Tile(x, y, width, height);
    }
}
