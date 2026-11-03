package fr.curie.miclearning.apposeplugin.sampvs;

import fr.curie.miclearning.apposeplugin.PromptRois;
import fr.curie.miclearning.tools.detection.DetectionUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Immutable description of a single promptable-visual-segmentation run over a video: an arbitrary
 * number of independent objects, each identified purely by visual prompts.
 * Prompts are resolved on every frame that has one, for every object. Tracking runs forward
 * from {@link #getStartFrame()} to {@link #getLastFrame()}, and if bidirectional, backward from
 * {@link #getStartFrame()} to {@link #getFirstFrame()} as a second, independent pass.
 * Built once (via {@link Builder}) after the user dialog (or macro parsing) completes.
 */
public final class PvsVideoRunConfig {

    private final String modelPath;

    private final List<String> objectNames; // name given by user to 1 object - row order, index-aligned with the object index used in framePrompts
    private final Map<String, Integer> classIdMap; // object name -> output RoiManager group id

    // 0-indexed frame -> 0-indexed object index -> the prompt(s) defined on that frame for that object
    private final Map<Integer, Map<Integer, PromptRois>> framePrompts;

    private final int firstFrame; // 0-indexed, inclusive; frame to go back to if bidirectional, firstFrame = startFrame otherwise
    private final int startFrame; // 0-indexed; frame where both passes start
    private final int lastFrame; // 0-indexed, inclusive
    private final boolean bidirectional;

    private final PvsModelParameters modelParams;
    private final DetectionUtils.OutputOptions outputOptions;

    private PvsVideoRunConfig(Builder b) {
        this.modelPath = b.modelPath;
        this.objectNames = Collections.unmodifiableList(new ArrayList<>(b.objectNames));
        this.classIdMap = Collections.unmodifiableMap(new HashMap<>(b.classIdMap));
        this.framePrompts = Collections.unmodifiableMap(new TreeMap<>(b.framePrompts));
        this.firstFrame = b.firstFrame;
        this.startFrame = b.startFrame;
        this.lastFrame = b.lastFrame;
        this.bidirectional = b.bidirectional;
        this.modelParams = b.modelParams;
        this.outputOptions = b.outputOptions;
    }

    public String getModelPath() { return modelPath; }
    public List<String> getObjectNames() { return objectNames; }
    public Map<String, Integer> getClassIdMap() { return classIdMap; }
    public Map<Integer, Map<Integer, PromptRois>> getFramePrompts() { return framePrompts; }
    public int getFirstFrame() { return firstFrame; }
    public int getStartFrame() { return startFrame; }
    public int getLastFrame() { return lastFrame; }
    public int getFrameCount() { return lastFrame - firstFrame + 1; }
    public boolean isBidirectional() { return bidirectional; }
    public PvsModelParameters getModelParams() { return modelParams; }
    public DetectionUtils.OutputOptions getOutputOptions() { return outputOptions; }

    public static final class Builder {
        private String modelPath;
        private List<String> objectNames = new ArrayList<>();
        private Map<String, Integer> classIdMap = new HashMap<>();
        private Map<Integer, Map<Integer, PromptRois>> framePrompts = new TreeMap<>();
        private int firstFrame;
        private int startFrame;
        private int lastFrame;
        private boolean bidirectional;
        private PvsModelParameters modelParams;
        private DetectionUtils.OutputOptions outputOptions;

        public Builder modelPath(String modelPath) {
            this.modelPath = modelPath;
            return this;
        }

        public Builder objectNames(List<String> objectNames) {
            this.objectNames = objectNames != null ? objectNames : new ArrayList<>();
            return this;
        }

        public Builder classIdMap(Map<String, Integer> classIdMap) {
            this.classIdMap = classIdMap != null ? classIdMap : new HashMap<>();
            return this;
        }

        public Builder framePrompts(Map<Integer, Map<Integer, PromptRois>> framePrompts) {
            this.framePrompts = framePrompts != null ? framePrompts : new TreeMap<>();
            return this;
        }

        /** all 0-indexed; bidirectional when {@code firstFrame < startFrame} */
        public Builder frameRange(int firstFrame, int startFrame, int lastFrame) {
            this.firstFrame = firstFrame;
            this.startFrame = startFrame;
            this.lastFrame = lastFrame;
            this.bidirectional = firstFrame < startFrame;
            return this;
        }

        public Builder modelParams(PvsModelParameters modelParams) {
            this.modelParams = modelParams;
            return this;
        }

        public Builder outputOptions(DetectionUtils.OutputOptions outputOptions) {
            this.outputOptions = outputOptions;
            return this;
        }

        /**
         * Validates the configuration and builds the {@link PvsVideoRunConfig}.
         * @throws IllegalStateException if the configuration is incomplete or inconsistent
         */
        public PvsVideoRunConfig build() {
            Objects.requireNonNull(modelPath, "modelPath must be set");
            Objects.requireNonNull(modelParams, "modelParams must be set");
            Objects.requireNonNull(outputOptions, "outputOptions must be set");
            if (objectNames.isEmpty()) {
                throw new IllegalStateException("At least one object must be provided.");
            }
            if (firstFrame < 0) {
                throw new IllegalStateException("firstFrame (" + firstFrame + ") must be >= 0");
            }
            if (startFrame < firstFrame) {
                throw new IllegalStateException("startFrame (" + startFrame + ") must be >= firstFrame (" + firstFrame + ")");
            }
            if (lastFrame < startFrame) {
                throw new IllegalStateException("lastFrame (" + lastFrame + ") must be >= startFrame (" + startFrame + ")");
            }
            boolean anyUsablePrompt = framePrompts.values().stream()
                    .flatMap(perObject -> perObject.values().stream())
                    .anyMatch(PromptRois::hasPositive);
            if (!anyUsablePrompt) {
                throw new IllegalStateException("No positive visual prompt provided for any object.");
            }
            return new PvsVideoRunConfig(this);
        }
    }
}