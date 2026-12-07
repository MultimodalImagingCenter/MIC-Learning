package fr.curie.miclearning.apposeplugin.sampcs;

import fr.curie.miclearning.apposeplugin.DialogHelpBar;
import fr.curie.miclearning.apposeplugin.DialogUiSupport;
import fr.curie.miclearning.apposeplugin.ModelPathDialogs;
import fr.curie.miclearning.tools.tiling.TilingOptions;
import fr.curie.miclearning.tools.tiling.TilingUtils;
import ij.IJ;
import ij.Prefs;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Modal dialog for the rarely-tuned SAM3 detection parameters
 * + (for video) the tracking settings and optional tracking model path
 * + (for image) the tiling options
 */
class Sam3AdvancedParametersDialog extends JDialog {

    private static final String PREF_LAST_TRACK_MODEL_KEY = "miclearning.lastmodeldir.videopcs.trackingmodel";

    private final Sam3ModelParameters params;
    private final boolean includeTracking;
    private String trackingModelPath;

    private JTextField maskThresholdField;
    private JTextField maskSideLengthField;
    private JCheckBox coordinateEncodingCB;

    private JCheckBox useTilingCB;
    private JTextField tileWidthField;
    private JTextField tileHeightField;
    private JTextField tileOverlapField;
    private JTextField mergeIoSThresholdField;

    private JTextField trackingModelPathField;
    private JTextField trackThresholdField;
    private JTextField removeAfterField;
    private JTextField trackSideLengthField;
    private JTextField boxIouField;

    /** Shows the dialog with detection + tiling settings ; blocks until the dialog is closed. */
    static void showForImage(Dialog owner, Sam3ModelParameters params, int minWidth) {
        new Sam3AdvancedParametersDialog(owner, params, false, null, minWidth).setVisible(true);
    }

    /**
     * Shows the dialog with detection + tracking settings ; blocks until the dialog is closed.
     *
     * @return the tracking model path chosen, {@code null} if the field was left empty (use the
     * detection model for tracking), or {@code currentTrackingModelPath} if the dialog was canceled
     */
    static String showForVideo(Dialog owner, Sam3ModelParameters params, String currentTrackingModelPath, int minWidth) {
        Sam3AdvancedParametersDialog dialog = new Sam3AdvancedParametersDialog(owner, params, true, currentTrackingModelPath, minWidth);
        dialog.setVisible(true);
        return dialog.trackingModelPath;
    }

    private Sam3AdvancedParametersDialog(Dialog owner, Sam3ModelParameters params, boolean includeTracking,
                                          String currentTrackingModelPath, int minWidth) {
        super(owner, "Advanced parameters", true);
        this.params = params;
        this.includeTracking = includeTracking;
        this.trackingModelPath = currentTrackingModelPath;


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
        if (!includeTracking) { // tiling included if not image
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

        tileHeightField = new JTextField(String.valueOf(tiling.tileHeight), 6);
        addRow(fields, c, 2, helpBar, "Tile height (px):", tileHeightField,
                "Height of each tile, in pixels.");

        tileOverlapField = new JTextField(String.valueOf(Math.round(tiling.overlap * 100)), 6);
        addRow(fields, c, 3, helpBar, "Overlap (%):", tileOverlapField,
                "Percentage of a tile overlapping with its neighbours (0-" + Math.round(Sam3ModelParameters.MAX_TILE_OVERLAP * 100) + "). \n"
                        + "Should be larger than the objects.");

        mergeIoSThresholdField = new JTextField(String.valueOf(tiling.mergeIoSThreshold), 6);
        addRow(fields, c, 4, helpBar, "Merge IoS threshold:", mergeIoSThresholdField,
                "Two detections from different tiles are merged into  if their overlap area, divided by the area \n"
                        + "of the smaller one (Intersection over Smaller), is above this value. \n"
                        + "Lower = merges more readily (fewer duplicates, but close objects may be fused); higher = stricter.");

        Runnable updateEnabled = () -> {
            boolean enabled = useTilingCB.isSelected();
            tileWidthField.setEnabled(enabled);
            tileHeightField.setEnabled(enabled);
            tileOverlapField.setEnabled(enabled);
            mergeIoSThresholdField.setEnabled(enabled);
        };
        useTilingCB.addActionListener(e -> updateEnabled.run());
        updateEnabled.run();

        panel.add(fields, BorderLayout.CENTER);
        return panel;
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
        cancelButton.addActionListener(e -> dispose());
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

            int tileWidth = parseInt(tileWidthField.getText(), tiling.tileWidth);
            if (tileWidth <= 0) {
                IJ.log("Tile width must be >0. using previous value: " + tiling.tileWidth);
                tileWidth = tiling.tileWidth;
            }
            int tileHeight = parseInt(tileHeightField.getText(), tiling.tileHeight);
            if (tileHeight <= 0) {
                IJ.log("Tile height must be >0. using previous value: " + tiling.tileHeight);
                tileHeight = tiling.tileHeight;
            }
            tiling.setWidthAndHeight(tileWidth, tileHeight);

            double overlapPercent = parseDouble(tileOverlapField.getText(), tiling.overlap * 100);
            if (overlapPercent < 0 || overlapPercent > Sam3ModelParameters.MAX_TILE_OVERLAP * 100) {
                IJ.log("Tile overlap must be between 0 and " + Math.round(Sam3ModelParameters.MAX_TILE_OVERLAP * 100)
                        + "%. using previous value: " + Math.round(tiling.overlap * 100) + "%");
                overlapPercent = tiling.overlap * 100;
            }
            tiling.overlap = overlapPercent / 100.0;

            double mergeIoSThreshold =  parseDouble(mergeIoSThresholdField.getText(), tiling.mergeIoSThreshold);
            if (mergeIoSThreshold <= 0 || mergeIoSThreshold >=1) {
                IJ.log("Merge IoS threshold must be between 0 and 1. using previous value: " + tiling.mergeIoSThreshold);
                mergeIoSThreshold = tiling.mergeIoSThreshold;
            }
            tiling.mergeIoSThreshold = mergeIoSThreshold;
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

        dispose();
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