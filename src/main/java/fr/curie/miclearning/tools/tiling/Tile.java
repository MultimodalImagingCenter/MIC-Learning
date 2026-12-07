package fr.curie.miclearning.tools.tiling;

/**
 * parameter (x and y offset, height and width) for 1 tile
 */
public class Tile {
    public int x_offset;
    public int y_offset;
    public int tile_width;
    public int tile_height;

    public Tile(int x_offset, int y_offset, int tile_width, int tile_height) {
        this.x_offset = x_offset;
        this.y_offset = y_offset;
        this.tile_width = tile_width;
        this.tile_height = tile_height;
    }

    public boolean validTile() {
        return x_offset >= 0 & y_offset >= 0 & tile_width > 0 & tile_height > 0;
    }
}
