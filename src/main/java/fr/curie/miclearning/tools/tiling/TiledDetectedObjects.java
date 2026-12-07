package fr.curie.miclearning.tools.tiling;

import ai.djl.modality.cv.output.BoundingBox;
import fr.curie.miclearning.tools.detection.DetectedObjects;
import ai.djl.modality.cv.output.Mask;

import java.util.List;

public class TiledDetectedObjects extends DetectedObjects {
    private static final long serialVersionUID = 1L;
    private List<Tile> tiles;


    public TiledDetectedObjects(List<String> classNames, List<Double> probabilities, List<BoundingBox> boundingBoxes,
                                List<Tile> tiles) {
        super(classNames, probabilities, boundingBoxes);
        this.topK = Integer.MAX_VALUE;
        this.tiles = tiles;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Classification> T item(int index) {
        return (T) (new TiledDetectedObject(
                (DetectedObject) super.item(index),
                (Tile) tiles.get(index)));
    }




    public static class TiledDetectedObject extends DetectedObjects.DetectedObject {
        private Tile tile;

        public TiledDetectedObject(String className, double probability, BoundingBox boundingBox,
                                   Tile tile) {
            super(className, probability, boundingBox);
            this.tile = tile;
        }

        public TiledDetectedObject(String className, double probability, BoundingBox boundingBox,
                                   int x_offset, int y_offset,
                                   int tile_width, int tile_height) {
            super(className, probability, boundingBox);
            this.tile = new Tile(x_offset, y_offset, tile_width, tile_height);
        }

        public TiledDetectedObject(String className, double probability, BoundingBox boundingBox) {
            super(className, probability, boundingBox);
            this.tile = null;
        }

        public TiledDetectedObject(DetectedObject detectedObject,
                                   Tile tile) {
            super(detectedObject.getClassName(), detectedObject.getProbability(), detectedObject.getBoundingBox());
            this.tile = tile;
        }

        public Tile getTile() {return this.tile;}
        public int getXOffset() {return this.tile.x_offset;}
        public int getYOffset() {return this.tile.y_offset;}
        public int getTileHeight() {return this.tile.tile_height;}
        public int getTileWidth() {return this.tile.tile_width;}

        public String toString() {
            double probability = this.getProbability();
            StringBuilder sb = new StringBuilder(200);
            sb.append("{\"className\": \"").append(this.getClassName()).append("\", \"probability\": ");
            if (probability < 1.0E-5) {
                sb.append(String.format("%.1e", probability));
            } else {
                probability = (double)((float)((int)(probability * (double)100000.0F)) / 100000.0F);
                sb.append(String.format("%.5f", probability));
            }

            if (this.getBoundingBox() != null) {
                sb.append(", \"boundingBox\": x: ").append(this.getBoundingBox().getBounds().getX())
                        .append(" y: ").append(this.getBoundingBox().getBounds().getY())
                        .append(" width: ").append(this.getBoundingBox().getBounds().getHeight())
                        .append(" height: ").append(this.getBoundingBox().getBounds().getHeight());

                sb.append(", \"mask?\": ").append((this.getBoundingBox() instanceof Mask));
            }

            if (this.tile != null){
                if (this.tile.validTile()) {
                    sb.append(" \"tiles\": ");
                    sb.append(" \"offset\": \"x_offset\": ").append(this.getXOffset())
                            .append(" \"y_offset\": ").append(this.getYOffset());
                    sb.append(", \"tile dimensions\": \"width\": ").append(this.getTileWidth())
                            .append(" \"height\": ").append(this.getTileHeight());
                }
            }

            sb.append('}');
            return sb.toString();
        }
    }
}
