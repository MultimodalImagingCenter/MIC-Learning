package fr.curie.miclearning.apposeplugin.sampcs;

import fr.curie.miclearning.apposeplugin.DialogHelpBar;
import fr.curie.miclearning.apposeplugin.DialogUiSupport;
import fr.curie.miclearning.apposeplugin.ModelPathDialogs;
import fr.curie.miclearning.tools.tiling.Tile;
import fr.curie.miclearning.tools.tiling.TilingOptions;
import fr.curie.miclearning.tools.tiling.TilingUtils;
import ij.IJ;
import ij.ImageListener;
import ij.ImagePlus;
import ij.Prefs;
import ij.gui.ImageCanvas;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.gui.Toolbar;

import javax.swing.*;
import java.awt.Color;
import java.awt.BasicStroke;
import java.awt.Point;
import java.awt.Dialog;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Modal dialog for the rarely-tuned SAM3 detection parameters
 * + (for video) the tracking settings and optional tracking model path
 * + (for image) the tiling options
 */
class Sam3AdvancedParametersDialog extends JDialog {

    private static final String PREF_LAST_TRACK_MODEL_KEY = "miclearning.lastmodeldir.videopcs.trackingmodel";

    /** Above this number of tiles, the preview is not drawn (too many ROIs would freeze ImageJ). */
    private static final int MAX_PREVIEW_TILES = 1000;
    /** outline color of the tile preview. */
    private static final Color TILE_OUTLINE_COLOR = Color.RED;
    private static final Color TILE_FILL_COLOR = new Color(255, 0, 0, 35); // translucent red
    /** 1 px dashed line: 4 px drawn, 4 px gap. */
    private static final BasicStroke TILE_OUTLINE_STROKE = new BasicStroke(
            1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{4f, 4f}, 0f);
    /** outline color of the reference tile preview. */
    private static final Color REFERENCE_OUTLINE_COLOR = Color.BLUE;
    private static final Color REFERENCE_FILL_COLOR = new Color(0, 0, 255, 20); // translucent blue
    private static final BasicStroke REFERENCE_OUTLINE_STROKE = new BasicStroke(2f); // solid line, thicker than the red dashed one
    /** outline color of the manually chosen reference tile. */
    private static final Color MANUAL_REFERENCE_OUTLINE_COLOR = new Color(0, 255, 255);
    private static final BasicStroke MANUAL_REFERENCE_OUTLINE_STROKE = new BasicStroke(2f);
    private final ImagePlus imp;
    /** Overlay the image had before the dialog opened, restored when the dialog closes. used if overlay modified by tile preview. */
    private final Overlay originalOverlay;
    /** id of the tool selected before the dialog opened, restored when the dialog closes. used only in image mode. */
    private final int originalToolId;
    /** selection the image had before the dialog opened, restored when the dialog closes. */
    private final Roi originalRoi;
    private boolean previewShown = false;
    /** Get the list of roi per concept for a frame. used to compute and display the reference tile. null for video. */
    private final IntFunction<Map<String, List<double[]>>> visualRoisAtFrame;

    private final Sam3ModelParameters params;
    private final boolean includeTracking;
    private String trackingModelPath;

    private JTextField maskThresholdField;
    private JTextField maskSideLengthField;
    private JCheckBox coordinateEncodingCB;

    // tiling
    private JCheckBox useTilingCB;
    private JTextField tileWidthField;
    private int currentTileWidth;
    private JTextField tileHeightField;
    private int currentTileHeight;
    private JTextField tileOverlapField;
    private double currentTileOverlap; // in percent, [0, MAX_TILE_OVERLAP * 100]
    private JTextField mergeIoSThresholdField;
    private final Overlay overlay = new Overlay();
    private JToggleButton referenceTileButton;
    private final Map<Integer, Point> workingManualReferences; // manually defined reference tile, saved in the tiling options when the user clicks on ok
    private Roi shownReferenceSelection;
    /** True once a manual reference selection was shown: the tool and the selection must then be restored on close. */
    private boolean referenceSelectionUsed = false;

    // tracking
    private JTextField trackingModelPathField;
    private JTextField trackThresholdField;
    private JTextField removeAfterField;
    private JTextField trackSideLengthField;
    private JTextField boxIouField;

    /** Redraws the tile preview when the displayed slice changes. Registered only for images.*/
    private final ImageListener sliceListener;
    private int lastSlice;
    /** Snaps the manual reference selection to the tile size and saves its position when the mouse is released. */
    private final MouseAdapter canvasMouseListener;
    /** Canvas the mouse listener is added to, kept to remove it from the same object; null for video or an image without a window. */
    private final ImageCanvas canvas;

    /** Shows the dialog with detection + tiling settings ; blocks until the dialog is closed. */
    static void showForImage(Dialog owner, Sam3ModelParameters params, int minWidth, ImagePlus imp,IntFunction<Map<String, List<double[]>>> visualRoisAtFrame) {
        new Sam3AdvancedParametersDialog(owner, params, false, null, minWidth, imp, visualRoisAtFrame).setVisible(true);
    }

    /**
     * Shows the dialog with detection + tracking settings ; blocks until the dialog is closed.
     *
     * @return the tracking model path chosen, {@code null} if the field was left empty (use the
     * detection model for tracking), or {@code currentTrackingModelPath} if the dialog was canceled
     */
    static String showForVideo(Dialog owner, Sam3ModelParameters params, String currentTrackingModelPath, int minWidth) {
        Sam3AdvancedParametersDialog dialog = new Sam3AdvancedParametersDialog(owner, params, true, currentTrackingModelPath, minWidth, null, null);
        dialog.setVisible(true);
        return dialog.trackingModelPath;
    }

    private Sam3AdvancedParametersDialog(Dialog owner, Sam3ModelParameters params, boolean includeTracking,
                                         String currentTrackingModelPath, int minWidth, ImagePlus imp,
                                         IntFunction<Map<String, List<double[]>>> visualRoisAtFrame) {
        super(owner, "Advanced parameters", Dialog.ModalityType.DOCUMENT_MODAL); // does not block the image
        this.params = params;
        this.includeTracking = includeTracking;
        this.trackingModelPath = currentTrackingModelPath;
        this.imp = imp;
        this.originalOverlay = (imp != null) ? imp.getOverlay() : null;
        this.originalToolId = Toolbar.getToolId();
        this.originalRoi = (imp != null) ? imp.getRoi() : null;
        this.visualRoisAtFrame = visualRoisAtFrame;
        this.canvas = (imp != null) ? imp.getCanvas() : null;

        if (imp != null) lastSlice = imp.getCurrentSlice();
        workingManualReferences = new HashMap<>(params.getTilingOptions().manualReferences); // copy of the references ; contains only the regions the user actually set

        // redraws the tile preview, updates the "choose reference tile" button and the manually chosen reference tile when the displayed slice changes
        sliceListener = new ImageListener() {
            @Override
            public void imageOpened(ImagePlus imagePlus) {} // no need to do anything
            @Override
            public void imageClosed(ImagePlus imagePlus) {} // no need to do anything
            @Override
            public void imageUpdated(ImagePlus updated) {
                if (updated != imp) return;
                if (imp.getCurrentSlice() != lastSlice) {
                    updateTileOverlay();
                    updateReferenceButton();
                    updateReferenceSelection();
                    lastSlice = imp.getCurrentSlice();
                }
            }
        };

        // if the user modifies the selection, register the new one ; re-create it if it was removed
        canvasMouseListener = new MouseAdapter() {
            @Override
            public void mouseReleased(MouseEvent e) {
                if (shownReferenceSelection == null) return; // no manual selection on the frame
                Roi current = imp.getRoi();
                if (current == null) { // the selection was removed (e.g. by a click outside the selection), so we need to put it back
                    updateReferenceSelection();
                    return;
                }
                // update the list of manually chosen reference tiles with the new selection
                Point newStartPoint = current.getBounds().getLocation();
                workingManualReferences.put(imp.getCurrentSlice(), newStartPoint);
                updateReferenceSelection(); // re-create the selection at tile size, clamped inside the image
            }
        };

        if (imp != null) {
            // redraws the tile preview, updates the "choose reference tile" button and the manually chosen reference tile when the displayed slice changes
            ImagePlus.addImageListener(sliceListener);
            // redraws the tile preview, updates the "choose reference tile" button and the manually chosen reference tile when the user clicks on the dialog window (e.g. after a ROI change)
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowActivated(WindowEvent e) {
                    updateTileOverlay();
                    updateReferenceButton();
                    updateReferenceSelection();
                }
            });
        }
        // snaps and saves the manual reference selection when the user releases the mouse on the image
        if (canvas != null) canvas.addMouseListener(canvasMouseListener);

        // dispose() fires windowClosed, whether the dialog is closed with OK, Cancel or the window's X button
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                ImagePlus.removeImageListener(sliceListener); // remove the listener when the window is closed
                if (canvas != null) canvas.removeMouseListener(canvasMouseListener);
                restoreOverlay();
                // put back the tool and the selection, only if the manual reference selection replaced them
                if (imp != null && referenceSelectionUsed) {
                    IJ.setTool(originalToolId);
                    imp.setRoi(originalRoi); // a null Roi removes the selection
                }
            }
        });
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        setContentPane(content);

        DialogHelpBar helpBar = new DialogHelpBar(this, DialogHelpBar.loadSavedMode());
        content.add(helpBar.getPanel());
        content.add(Box.createVerticalStrut(8));

        if (includeTracking) {
            content.add(buildTrackingModelPanel(helpBar));
            content.add(Box.createVerticalStrut(8));
        }
        content.add(buildDetectionSettingsPanel(helpBar));
        if (!includeTracking) { // tiling included if image
            content.add(Box.createVerticalStrut(8));
            content.add(buildTilingPanel(helpBar));
        }
        if (includeTracking) {
            content.add(Box.createVerticalStrut(8));
            content.add(buildTrackingSettingsPanel(helpBar));
        }
        content.add(Box.createVerticalStrut(8));
        content.add(buildButtonsPanel());

        // honor the same interface-scale preference as Sam3ConceptDialogBase's dialogs
        double uiScale = Prefs.get(DialogUiSupport.PREF_UI_SCALE_KEY, DialogUiSupport.DEFAULT_UI_SCALE);
        if (uiScale != 1.0) {
            DialogUiSupport.rescaleFonts(getContentPane(), uiScale);
            helpBar.rescaleFont(uiScale);
        }

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        pack();
        helpBar.lockWidth(Math.max(getPreferredSize().width, minWidth));
        pack();
        setLocationRelativeTo(owner);
    }

    /** Section-title style matching {@link DialogUiSupport#createSectionTitle} */
    private JLabel sectionTitle(String text) {
        return DialogUiSupport.createSectionTitle(text);
    }

    private void addRow(JPanel panel, GridBagConstraints c, int row, DialogHelpBar helpBar,
                         String label, JComponent field, String hint) {
        c.gridx = 0; c.gridy = row; c.gridwidth = 1; c.weightx = 0;
        JLabel jLabel = new JLabel(label);
        panel.add(jLabel, c);
        c.gridx = 1; c.weightx = 1;
        panel.add(field, c);
        helpBar.attachHelp(jLabel, hint);
        helpBar.attachHelp(field, hint);
    }

    private JPanel buildTrackingModelPanel(DialogHelpBar helpBar) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEtchedBorder());
        panel.add(sectionTitle("Tracking model"), BorderLayout.NORTH);

        JPanel inner = new JPanel(new BorderLayout());
        inner.add(new JLabel("Optional: use a different model for tracking (SAM2 or SAM3)."), BorderLayout.NORTH);

        JPanel fields = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.fill = GridBagConstraints.HORIZONTAL;

        // only the saved tracking model is proposed: an empty field means "same as the detection model"
        String savedPath = Prefs.get(PREF_LAST_TRACK_MODEL_KEY, null);
        String defaultPath = (savedPath != null && Files.isRegularFile(Paths.get(savedPath))) ? savedPath : "";
        trackingModelPathField = new JTextField(defaultPath, 40);
        String trackingModelHint = "Path to a SAM2 or SAM3 model checkpoint used for tracking instead of the detection model.\n"
                + "Leave empty to use the detection model for both.";

        c.gridx = 0; c.gridy = 0; c.weightx = 0;
        JLabel modelLabel = new JLabel("Model path:");
        fields.add(modelLabel, c);
        c.gridx = 1; c.weightx = 1;
        fields.add(trackingModelPathField, c);
        helpBar.attachHelp(modelLabel, trackingModelHint);
        helpBar.attachHelp(trackingModelPathField, trackingModelHint);

        JButton browseButton = new JButton("Browse...");
        browseButton.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            File current = new File(trackingModelPathField.getText());
            if (current.exists()) chooser.setSelectedFile(current);
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                trackingModelPathField.setText(chooser.getSelectedFile().getAbsolutePath());
            }
        });
        c.gridx = 2; c.weightx = 0;
        fields.add(browseButton, c);

        inner.add(fields, BorderLayout.CENTER);
        panel.add(inner, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildDetectionSettingsPanel(DialogHelpBar helpBar) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEtchedBorder());
        panel.add(sectionTitle("Detection settings"), BorderLayout.NORTH);

        JPanel fields = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.fill = GridBagConstraints.HORIZONTAL;

        maskThresholdField = new JTextField(String.valueOf(params.getMaskScoreThreshold()), 6);
        addRow(fields, c, 0, helpBar, "Mask score threshold:", maskThresholdField,
                "Minimum per-pixel mask score (centered on 0) for a pixel to be included in the mask.");

        maskSideLengthField = new JTextField(String.valueOf(params.getMaxSideLengthDetect()), 6);
        addRow(fields, c, 1, helpBar, "Segmentation masks side length:", maskSideLengthField,
                "Masks are downsized to at most this side length (pixels) during detection. \n"
                        + "Lower this value for faster results but coarser segmentation.");

        coordinateEncodingCB = new JCheckBox("Include coordinate encoding", params.isIncludeCoordinateEncoding());
        c.gridx = 0; c.gridy = 2; c.gridwidth = 2; c.weightx = 0;
        fields.add(coordinateEncodingCB, c);

        panel.add(fields, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildTilingPanel(DialogHelpBar helpBar) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEtchedBorder());
        panel.add(sectionTitle("Tiling"), BorderLayout.NORTH);

        JPanel fields = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.fill = GridBagConstraints.HORIZONTAL;

        TilingOptions tiling = params.getTilingOptions();

        useTilingCB = new JCheckBox("Use tiling", tiling.useTiling);
        c.gridx = 0; c.gridy = 0; c.gridwidth = 2; c.weightx = 0;
        fields.add(useTilingCB, c);
        helpBar.attachHelp(useTilingCB, "Cut each image into overlapping tiles, analyse each tile independently, then merge the results. \n"
                + "Useful when objects are too small to be detected on the whole image, but longer.");

        tileWidthField = new JTextField(String.valueOf(tiling.tileWidth), 6);
        addRow(fields, c, 1, helpBar, "Tile width (px):", tileWidthField,
                "Width of each tile, in pixels. Each tile is resized to the segmentation masks side length before detection.");
        tileWidthField.addActionListener(e -> refreshTilePreview());
        tileWidthField.addFocusListener(onFocusLost(this::refreshTilePreview));
        currentTileWidth = tiling.tileWidth;

        tileHeightField = new JTextField(String.valueOf(tiling.tileHeight), 6);
        addRow(fields, c, 2, helpBar, "Tile height (px):", tileHeightField,
                "Height of each tile, in pixels.");
        tileHeightField.addActionListener(e -> refreshTilePreview());
        tileHeightField.addFocusListener(onFocusLost(this::refreshTilePreview));
        currentTileHeight = tiling.tileHeight;

        tileOverlapField = new JTextField(formatPercent(clampOverlap(tiling.overlap * 100)), 6);
        addRow(fields, c, 3, helpBar, "Overlap (%):", tileOverlapField,
                "Percentage of a tile overlapping with its neighbours (0-" + Math.round(Sam3ModelParameters.MAX_TILE_OVERLAP * 100) + "). \n"
                        + "Should be larger than the objects.");
        tileOverlapField.addActionListener(e -> refreshTilePreview());
        tileOverlapField.addFocusListener(onFocusLost(this::refreshTilePreview));
        currentTileOverlap = clampOverlap(tiling.overlap * 100);

        mergeIoSThresholdField = new JTextField(String.valueOf(tiling.mergeIoSThreshold), 6);
        addRow(fields, c, 4, helpBar, "Merge IoS threshold:", mergeIoSThresholdField,
                "Two detections from different tiles are merged into one if their overlap area, divided by the area \n"
                        + "of the smaller one (Intersection over Smaller), is above this value. \n"
                        + "Lower = merges more readily (fewer duplicates, but close objects may be fused); higher = stricter.");

        referenceTileButton = new JToggleButton("Choose reference tile");
        c.gridx = 0; c.gridy = 5; c.gridwidth = 2; c.weightx = 0;
        fields.add(referenceTileButton, c);
        helpBar.attachHelp(referenceTileButton, () -> {
            String text;
            if (!useTilingCB.isSelected()) {
                text = "Tiling is not activated. Enable tiling to choose a reference tile.";
                return new DialogHelpBar.Hint(text, DialogHelpBar.DEFAULT_INSTRUCTION_COLOR);
            }
            if (!referenceTileButton.isEnabled()) {
                text = "No visual exemplar on this frame. To choose the reference tile, \n" +
                        "use a positive/negative visual group with ROIs on this frame.";
                return new DialogHelpBar.Hint(text, DialogHelpBar.DEFAULT_INSTRUCTION_COLOR);
            }
            if (!referenceTileButton.isSelected()) {
                text = "Visual exemplars are encoded on one reference tile per frame, by default the tile fully containing  \n" +
                        "the most exemplars (highlighted in blue, one per concept).\n" +
                        "Exemplars outside it are ignored. Click to choose the region yourself for this frame.";
                return new DialogHelpBar.Hint(text, DialogHelpBar.DEFAULT_HELP_COLOR);
            }
            text = "Drag the cyan rectangle to choose this frame's region (used for all concepts).\n" +
                    "Click again to go back to automatic for this frame.";
            return new DialogHelpBar.Hint(text, DialogHelpBar.DEFAULT_HELP_COLOR);

        });
        referenceTileButton.addActionListener(e -> {
            int currentSlice = imp.getCurrentSlice();
            if (referenceTileButton.isSelected()) {
                // the button is only enabled when the map is non-empty (see updateReferenceButton)
                List<double[]> roisFirstConcept = visualRoisAtFrame.apply(currentSlice).values().iterator().next(); // get list of ROIs for the first concept
                List<Tile> tiles = currentTiles();
                Tile tile = TilingUtils.chooseReferenceTile(roisFirstConcept, tiles);
                Point startPoint = new Point(tile.x_offset, tile.y_offset);
                workingManualReferences.put(currentSlice, startPoint);
            }
            else workingManualReferences.remove(currentSlice);
            // hide (or show back) the automatic blue tiles, which are not used on a manual frame
            updateTileOverlay();
            // create a ROI corresponding to the manual tile if button selected, remove it if not selected
            updateReferenceSelection();
        });

        // enable tiling fields/buttons + update the manually chosen reference tile if tiling is selected
        Runnable updateEnabled = () -> {
            boolean enable = useTilingCB.isSelected();
            tileWidthField.setEnabled(enable);
            tileHeightField.setEnabled(enable);
            tileOverlapField.setEnabled(enable);
            mergeIoSThresholdField.setEnabled(enable);
            updateTileOverlay();
            updateReferenceButton();
            updateReferenceSelection();
        };
        useTilingCB.addActionListener(e -> updateEnabled.run());

        updateEnabled.run();

        panel.add(fields, BorderLayout.CENTER);
        return panel;
    }

    private List<Tile> currentTiles(){
        return TilingUtils.computeTiles(imp.getWidth(), imp.getHeight(), currentTileWidth, currentTileHeight, currentTileOverlap / 100);
    }

    private void updateTileOverlay() {
        if (!useTilingCB.isSelected()) {
            restoreOverlay();
            return;
        }
        // computeTiles clamps the tile size to the image size: the user's value is kept as typed, only the preview is clamped
        List<Tile> tiles = currentTiles();
        if (tiles.size() > MAX_PREVIEW_TILES) {
            restoreOverlay();
            IJ.showStatus("Tiling preview: too many tiles to display (" + tiles.size() + ")");
            return;
        }
        overlay.clear();
        // each tile gets two Rois: a translucent fill + an outline.
        for (Tile tile : tiles) {
            Roi fill = new Roi(tile.x_offset, tile.y_offset, tile.tile_width, tile.tile_height);
            fill.setFillColor(TILE_FILL_COLOR);
            overlay.add(fill);
        }
        for (Tile tile : tiles) {
            Roi outline = new Roi(tile.x_offset, tile.y_offset, tile.tile_width, tile.tile_height);
            outline.setStrokeColor(TILE_OUTLINE_COLOR);
            outline.setStroke(TILE_OUTLINE_STROKE);
            overlay.add(outline);
        }

        // highlight the automatic reference tiles; on a frame with a manual region, the cyan selection is the reference instead
        boolean manualFrame = workingManualReferences.containsKey(imp.getCurrentSlice());
        if (visualRoisAtFrame != null && !manualFrame) {
            Map<String, List<double[]>> roisPerConcept = visualRoisAtFrame.apply(imp.getCurrentSlice()); // Get the list of ROI per concept for the frame (no entry if no ROI on frame)
            for (Map.Entry<String, List<double[]>> entry : roisPerConcept.entrySet()) {
                List<double[]> rois = entry.getValue();
                Tile refTile = TilingUtils.chooseReferenceTile(rois, tiles); // for each concept, find the reference tile
                // once again, each tile gets two Rois: a translucent fill + an outline.
                Roi fill = new Roi(refTile.x_offset, refTile.y_offset, refTile.tile_width, refTile.tile_height);
                fill.setFillColor(REFERENCE_FILL_COLOR);
                overlay.add(fill);

                Roi outline = new Roi(refTile.x_offset, refTile.y_offset, refTile.tile_width, refTile.tile_height);
                outline.setStrokeColor(REFERENCE_OUTLINE_COLOR);
                outline.setStroke(REFERENCE_OUTLINE_STROKE);
                overlay.add(outline);
            }
        }

        imp.setOverlay(overlay); // setOverlay redraws the image
        previewShown = true;
    }

    /** Puts back the overlay the image had before the dialog opened, if the tile preview replaced it. */
    private void restoreOverlay() {
        if (!previewShown) return;
        imp.setOverlay(originalOverlay);
        previewShown = false;
    }

    /** Enable the "Choose reference tile" button if tiling is activated and the current frame contains prompt ROIs,
     * and set the selected state of the button (selected if an entry exists for the current frame)*/
    private void updateReferenceButton() {
        boolean enabled = useTilingCB.isSelected() && visualRoisAtFrame != null && !visualRoisAtFrame.apply(imp.getCurrentSlice()).isEmpty();
        referenceTileButton.setEnabled(enabled);
        referenceTileButton.setSelected(workingManualReferences.containsKey(imp.getCurrentSlice()));
    }

    /** If tiling selected and a manual reference tile exists: create on the image a ROI corresponding to the manual tile.
     * Otherwise, delete it.*/
    private void updateReferenceSelection() {
        if (useTilingCB.isSelected() && workingManualReferences.containsKey(imp.getCurrentSlice())) {
            IJ.setTool("rectangle");
            Point startPoint = workingManualReferences.get(imp.getCurrentSlice());
            Tile manualTile = TilingUtils.manualReferenceTile(startPoint, currentTileWidth, currentTileHeight, imp.getWidth(), imp.getHeight());

            Roi selection = new Roi(manualTile.x_offset, manualTile.y_offset, manualTile.tile_width, manualTile.tile_height);
            selection.setStrokeColor(MANUAL_REFERENCE_OUTLINE_COLOR);
            selection.setStroke(MANUAL_REFERENCE_OUTLINE_STROKE);
            imp.setRoi(selection);
            shownReferenceSelection = selection;
            referenceSelectionUsed = true;
        } else {
            if (shownReferenceSelection != null && imp.getRoi() == shownReferenceSelection) imp.deleteRoi();
            shownReferenceSelection = null;
        }
    }

    /** Builds a FocusListener that runs {@code action} when the component loses focus. */
    private static FocusAdapter onFocusLost(Runnable action) {
        return new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                action.run();
            }
        };
    }

    /** Parses a strictly positive integer; returns {@code fallback} if the text is not a number or is <= 0. */
    private int parsePositiveInt(String text, int fallback) {
        int value = parseInt(text, fallback);
        return (value > 0) ? value : fallback;
    }

    private double clampOverlap(double value) {
        return Math.max(0, Math.min(Sam3ModelParameters.MAX_TILE_OVERLAP * 100, value));
    }

    /** Formats a percentage without a trailing ".0" when it is a whole number (20.0 -> "20", 12.5 -> "12.5"). */
    private static String formatPercent(double value) {
        return (value == Math.rint(value)) ? String.valueOf((long) value) : String.valueOf(value);
    }

    /** Reads the tile fields (keeping the last valid value on an invalid entry) and redraws the preview + updates the manually chosen reference tile. */
    private void refreshTilePreview() {
        currentTileWidth = parsePositiveInt(tileWidthField.getText(), currentTileWidth);
        currentTileHeight = parsePositiveInt(tileHeightField.getText(), currentTileHeight);
        currentTileOverlap = clampOverlap(parseDouble(tileOverlapField.getText(), currentTileOverlap));

        tileWidthField.setText(String.valueOf(currentTileWidth));
        tileHeightField.setText(String.valueOf(currentTileHeight));
        tileOverlapField.setText(formatPercent(currentTileOverlap));
        updateTileOverlay();
        updateReferenceSelection();
    }

    private JPanel buildTrackingSettingsPanel(DialogHelpBar helpBar) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEtchedBorder());
        panel.add(sectionTitle("Tracking settings"), BorderLayout.NORTH);

        JPanel fields = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.fill = GridBagConstraints.HORIZONTAL;

        trackThresholdField = new JTextField(String.valueOf(params.getTrackingScoreThreshold()), 6);
        addRow(fields, c, 0, helpBar, "Tracking score threshold:", trackThresholdField,
                "Minimum presence score for an already-tracked object to be kept.");

        removeAfterField = new JTextField(String.valueOf(params.getRemoveAfterNMissed()), 6);
        addRow(fields, c, 1, helpBar, "Remove after N missed frames:", removeAfterField,
                "Remove a tracked object from memory after this many consecutive frames without detecting it. \n"
                        + "0 or less: never remove.");

        trackSideLengthField = new JTextField(String.valueOf(params.getMaxSideLengthTrack()), 6);
        addRow(fields, c, 2, helpBar, "Segmentation masks side length for tracking:", trackSideLengthField,
                "Masks are downsized to at most this side length (pixels) during tracking. \n"
                        + "Lower this value for faster results but coarser segmentation.");

        boxIouField = new JTextField(String.valueOf(params.getTrackingBoxIouThreshold()), 6);
        addRow(fields, c, 3, helpBar, "Box IoU threshold:", boxIouField,
                "Minimum IoU between two bounding boxes on two frames to consider them the same object. \n"
                        + "Lower this value if objects move a lot between frames.");

        panel.add(fields, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildButtonsPanel() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton okButton = new JButton("OK");
        okButton.addActionListener(e -> onOk());
        JButton cancelButton = new JButton("Cancel");
        cancelButton.addActionListener(e -> dispose()); // dispose fires windowClosed -> remove overlay and listener
        panel.add(okButton);
        panel.add(cancelButton);
        return panel;
    }

    private void onOk() {
        double maskScoreThreshold = parseDouble(maskThresholdField.getText(), params.getMaskScoreThreshold());
        params.setMaskScoreThreshold(maskScoreThreshold);

        int maxSideLengthDetect = parseInt(maskSideLengthField.getText(), params.getMaxSideLengthDetect());
        if (maxSideLengthDetect <= 0) {
            IJ.log("Mask side length of masks must be >0. using default value: " + params.getMaxSideLengthDetect());
            maxSideLengthDetect = params.getMaxSideLengthDetect();
        }
        params.setMaxSideLengthDetect(maxSideLengthDetect);

        params.setIncludeCoordinateEncoding(coordinateEncodingCB.isSelected());

        if (includeTracking) {
            String typedPath = trackingModelPathField.getText().trim();
            if (typedPath.isEmpty()) {
                // empty field: forget the saved tracking model and track with the detection model
                Prefs.set(PREF_LAST_TRACK_MODEL_KEY, null);
                Prefs.savePreferences();
                trackingModelPath = null;
            } else {
                String validated = ModelPathDialogs.validateAndSaveModelPath(typedPath, PREF_LAST_TRACK_MODEL_KEY);
                if (validated == null) return; // invalid path - keep the dialog open so the user can fix it
                trackingModelPath = validated;
            }
        }

        if (!includeTracking) {
            TilingOptions tiling = params.getTilingOptions();
            tiling.useTiling = useTilingCB.isSelected();

            // the fields may have been edited without pressing Enter nor leaving them: read them one last time
            refreshTilePreview();
            tiling.setWidthAndHeight(currentTileWidth, currentTileHeight);
            tiling.overlap = currentTileOverlap / 100.0;

            double mergeIoSThreshold = parseDouble(mergeIoSThresholdField.getText(), tiling.mergeIoSThreshold);
            if (mergeIoSThreshold <= 0 || mergeIoSThreshold >= 1) {
                IJ.log("Merge IoS threshold must be between 0 and 1. using previous value: " + tiling.mergeIoSThreshold);
                mergeIoSThreshold = tiling.mergeIoSThreshold;
            }
            tiling.mergeIoSThreshold = mergeIoSThreshold;

            // save the manual reference regions; manualReferences is final, so it is refilled rather than reassigned
            tiling.manualReferences.clear();
            tiling.manualReferences.putAll(workingManualReferences);
        }

        if (includeTracking) {
            double trackThreshold = parseDouble(trackThresholdField.getText(), params.getTrackingScoreThreshold());
            if (trackThreshold < 0) {
                IJ.log("Tracking score threshold must be >0. using default value: " + params.getTrackingScoreThreshold());
                trackThreshold = params.getTrackingScoreThreshold();
            }
            params.setTrackingScoreThreshold(trackThreshold);

            int removeAfterNMissed = parseInt(removeAfterField.getText(), params.getRemoveAfterNMissed());
            if (removeAfterNMissed <= 0) {
                IJ.log("Detected objects will never be removed from memory.");
            }
            params.setRemoveAfterNMissed(removeAfterNMissed);

            int maxSideLengthTrack = parseInt(trackSideLengthField.getText(), params.getMaxSideLengthTrack());
            if (maxSideLengthTrack <= 0) {
                IJ.log("Mask side length of masks must be >0. using default value: " + params.getMaxSideLengthTrack());
                maxSideLengthTrack = params.getMaxSideLengthTrack();
            }
            params.setMaxSideLengthTrack(maxSideLengthTrack);

            double trackingBoxIouThreshold = parseDouble(boxIouField.getText(), params.getTrackingBoxIouThreshold());
            if (trackingBoxIouThreshold < 0) {
                IJ.log("tracking box IoU threshold must be >0. using default value: " + params.getTrackingBoxIouThreshold());
                trackingBoxIouThreshold = params.getTrackingBoxIouThreshold();
            }
            params.setTrackingBoxIouThreshold(trackingBoxIouThreshold);
        }

        dispose(); // dispose fires windowClosed -> remove overlay and listener
    }

    private double parseDouble(String text, double fallback) {
        try {
            return Double.parseDouble(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private int parseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}