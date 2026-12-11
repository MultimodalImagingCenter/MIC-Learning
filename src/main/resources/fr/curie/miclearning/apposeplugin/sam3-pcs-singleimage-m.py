import appose

# ============================================================
# Communicate with Java (via Appose)
# ============================================================
appose_mode = 'task' in globals()  # 'task' is a global injected by Appose when running as a background task


def log_to_java(msg):
    """Send a progress/log message back to the Java side (or print, when run standalone for debugging)."""
    if appose_mode:
        task.update(message=str(msg))
    else:
        print(msg)


log_to_java("importing packages...")

import torch
import cv2
import numpy as np
from collections import deque
from muggled_sam.make_sam import make_sam_from_state_dict
import sys

log_to_java(f"Python : {sys.executable}")
log_to_java(f"Torch : {torch.__version__}")
log_to_java(f"CUDA available : {torch.cuda.is_available()}")
log_to_java(f"CUDA version : {torch.version.cuda}")

# ============================================================
# Small geometry helpers
# ============================================================

def xywh_to_norm_x1y1x2y2(box, img_height, img_width):
    """Convert a [x, y, w, h] pixel box to [(x1, y1), (x2, y2)] corner points normalized to [0, 1]."""
    x1, y1, w, h = box
    x2, y2 = x1 + w, y1 + h
    return [(x1 / img_width, y1 / img_height), (x2 / img_width, y2 / img_height)]


def norm_xy(point, img_height, img_width):
    """Convert an (x, y) pixel point to normalized [0, 1] coordinates."""
    x1, y1 = point
    return (x1 / img_width, y1 / img_height)


def split_rois(rois, img_height, img_width):
    """rois format: [[x,y,w,h], [x,y], ...] (absolute values) -> (normalized box list, normalized point list)."""
    box_list = []
    point_list = []
    for roi in rois:
        if len(roi) == 4:  # box
            box_list.append(xywh_to_norm_x1y1x2y2(roi, img_height, img_width))
        elif len(roi) == 2:  # point
            point_list.append(norm_xy(roi, img_height, img_width))
        else:
            log_to_java(f"unknown prompt size: prompt {roi}")
    return box_list, point_list


# ============================================================
# Tiling helpers
# ============================================================
def crop_tile(img, tile):
    tx, ty, tw, th = tile
    return np.ascontiguousarray(img[ty:ty + th, tx:tx + tw])


def roi_tile_overlap(roi, tile):
    """(fully inside the tile?, intersection area) of a [x,y,w,h] box or [x,y] point ROI with a [x,y,w,h] tile."""
    tx, ty, tw, th = tile
    if len(roi) == 4:
        x, y, w, h = roi
        iw = min(x + w, tx + tw) - max(x, tx)
        ih = min(y + h, ty + th) - max(y, ty)
        inside = x >= tx and y >= ty and x + w <= tx + tw and y + h <= ty + th
        return inside, max(0, iw) * max(0, ih)
    if len(roi) == 2:
        x, y = roi
        inside = tx <= x < tx + tw and ty <= y < ty + th
        return inside, 1.0 if inside else 0.0
    return False, 0.0

def rois_to_tile(rois, tile):
    """Keep the ROIs intersecting the tile, in tile-local pixel coordinates (boxes clipped to the tile).
    Returns (kept rois, number of dropped rois)."""
    tx, ty, tw, th = tile
    kept = []
    for roi in rois:
        if len(roi) == 4:
            x, y, w, h = roi
            x1, y1 = max(x, tx), max(y, ty)
            x2, y2 = min(x + w, tx + tw), min(y + h, ty + th)
            if x2 > x1 and y2 > y1:
                kept.append([x1 - tx, y1 - ty, x2 - x1, y2 - y1])
        elif len(roi) == 2:
            if roi_tile_overlap(roi, tile)[0]:
                kept.append([roi[0] - tx, roi[1] - ty])
    return kept, len(rois) - len(kept)


def mask_bbox(mask):
    """Pixel bounding box (x0, y0, x1, y1), x1/y1 exclusive, of a boolean mask, or None if the mask is empty."""
    rows = np.any(mask, axis=1)
    cols = np.any(mask, axis=0)
    if not rows.any():
        return None
    y0, y1 = np.where(rows)[0][[0, -1]]
    x0, x1 = np.where(cols)[0][[0, -1]]
    return int(x0), int(y0), int(x1) + 1, int(y1) + 1


def union_into(kept, det):
    """Merge detection 'det' into 'kept' (union of masks, max score)."""
    x0, y0 = min(kept["x0"], det["x0"]), min(kept["y0"], det["y0"])
    x1, y1 = max(kept["x1"], det["x1"]), max(kept["y1"], det["y1"])
    crop = np.zeros((y1 - y0, x1 - x0), dtype=bool)
    for d in (kept, det):
        crop[d["y0"] - y0:d["y1"] - y0, d["x0"] - x0:d["x1"] - x0] |= d["mask_cropped"]
    kept.update(x0=x0, y0=y0, x1=x1, y1=y1, mask_cropped=crop, area=int(crop.sum()),
                score=max(kept["score"], det["score"]), tiles=kept["tiles"] | det["tiles"], merged=True)


def should_merge(a, b, ios_threshold):
    """True if detections a and b come from disjoint tile sets and their mask intersection
    over the smaller mask area is > ios_threshold."""
    if a["mask_cropped"] is None or b["mask_cropped"] is None or a["tiles"] & b["tiles"]:
        return False # detections from the same tile were already de-duplicated by SAM3 -> no need to merge if 2 det on same tile

    ix0, iy0 = max(a["x0"], b["x0"]), max(a["y0"], b["y0"])
    ix1, iy1 = min(a["x1"], b["x1"]), min(a["y1"], b["y1"])
    if ix1 <= ix0 or iy1 <= iy0:
        return False # bounding boxes don't overlap

    # cut out the overlap rectangle from each crop
    a_part = a["mask_cropped"][iy0 - a["y0"]:iy1 - a["y0"], ix0 - a["x0"]:ix1 - a["x0"]]
    b_part = b["mask_cropped"][iy0 - b["y0"]:iy1 - b["y0"], ix0 - b["x0"]:ix1 - b["x0"]]
    intersection = np.logical_and(a_part, b_part).sum() # exact mask intersection

    # merge criteria = intersection over smaller
    smaller_area = min(a["area"], b["area"])
    return smaller_area > 0 and intersection / smaller_area > ios_threshold


def merge_tile_detections(detections, ios_threshold):
    """Union merge, per concept, of detections coming from different (overlapping) tiles.
    Two detections are merged if their mask intersection over the smaller mask area is > ios_threshold."""
    merged = []
    for concept_idx in sorted({d["concept"] for d in detections}): #split detections by concept
        candidates = sorted((d for d in detections if d["concept"] == concept_idx), key=lambda d: d["score"], reverse=True) # sort by descending order (the most confident detection act as "anchor")
        kept_list = [] #list of objects accepted for this concept

        # 1st pass: each candidate is merged into the first kept detection it matches
        for candidate in candidates:
            target = next((kept for kept in kept_list if should_merge(candidate, kept, ios_threshold)), None)
            if target is None:
                kept_list.append(candidate) # none of the previously kept detection is merged with the current candidate -> the candidate is a new detection, added to the kept list
            else:
                union_into(target, candidate)

        # 2nd pass: merge kept detections with each other until nothing changes.
        # Needed because the 1rst pass is order-dependent: e.g. at a 4-tile corner
        merged_any = True
        while merged_any:
            merged_any = False
            i = 0
            while i < len(kept_list):
                j = i + 1
                while j < len(kept_list):
                    if should_merge(kept_list[i], kept_list[j], ios_threshold):
                        union_into(kept_list[i], kept_list.pop(j)) # kept_list is sorted by score -> i is the anchor
                        merged_any = True
                    else:
                        j += 1
                i += 1

        merged.extend(kept_list)
    return merged


# ============================================================
# 1. Build SAM3 model
# ============================================================
device, dtype = "cpu", torch.float32
if torch.cuda.is_available():
    device, dtype = "cuda", torch.bfloat16
log_to_java(f"building model, using device: {device}...")
model_path = modelPath
sam_core = make_sam_from_state_dict(model_path)
detect_model = sam_core.get_detector_context()
detect_model.to(device=device, dtype=dtype)

# ============================================================
# 2. Pre-process input images
# ============================================================
log_to_java("pre processing images...")
images_input=imagesInput
frame_offset = frameOffset
narr = images_input.ndarray()

# fix dimension order (from (B,H,W,C) rgb to (B,H,W,C) bgr)
images_bgr = narr[..., ::-1]
n_frames, h_img, w_img = images_bgr.shape[:3]

# retrieve parameters
max_side_length=maxSideLength
confidence_threshold = confidenceThreshold
mask_threshold = maskThreshold
include_coordinate_encodings = includeCoordinateEncoding

# tiling: list of [x, y, w, h] (pixels) - a single tile covering the whole image if tiling is not used
tiles = [[int(v) for v in tile] for tile in tiles]
# reference tiles: 1 list of [x, y, w, h] (pixels) per frame, with one tile per concept - null if no visual exemplars
reference_tiles = referenceTiles
tile_merge_threshold = tileMergeThreshold
n_tiles = len(tiles)
use_tiling = n_tiles > 1
if use_tiling:
    log_to_java(f"tiling: {n_tiles} tiles of {tiles[0][2]}x{tiles[0][3]} px per frame")

# array needs to be saved in a contiguous memory block
images_bgr = np.ascontiguousarray(images_bgr).astype(np.uint8)
imgenc_config_dict = {"max_side_length": max_side_length, "use_square_sizing": True}

# retrieve prompts
# concept_labels/concept_texts/concept_text_used are frame-invariant, index-aligned lists: conceptLabels[concept_idx]="...";
# framePrompts[frame_idx][concept_idx] = {"positive_rois": [...], "negative_rois": [...]} (per-frame visual prompts, area ROIs sent as bounding boxes)
concept_labels = conceptLabels
concept_texts = conceptTexts
concept_text_used = conceptTextUsed
visual_prompts = framePrompts
n_concepts = len(concept_labels)

# queue for storing results arrays while Java retrieves it
shm_queue = deque(maxlen=10)

# ============================================================
# 3. Make predictions for each image (tile by tile), one concept at a time
# ============================================================
log_to_java("running prediction...")
for frame_idx, img in enumerate(images_bgr):
    if n_frames > 1:
        log_to_java(f"   Frame {frame_idx + 1}")

    # -- 3.1 resolve each concept's prompts for this frame
    # visual prompts are encoded on a single reference region (either tile automatically chosen or tile-size region chosen by user, done in java)
    # then re-used on the other tiles without coordinate encoding
    visual_prompts_this_frame = visual_prompts[frame_idx] #get visual prompts for this frame only, per concept
    concept_prompts = []  # per concept: None (skipped) or {"ref_tile": tile coordinates or None (text only), "kwargs": encode_exemplars kwargs}
    for concept_idx in range(n_concepts):
        label = concept_labels[concept_idx]
        prompts = visual_prompts_this_frame[concept_idx]
        pos_rois, neg_rois = prompts["positive_rois"], prompts["negative_rois"]

        if not concept_text_used[concept_idx] and len(pos_rois) == 0:
            log_to_java(f"      concept '{label}': no prompt on frame {frame_idx + 1}, skipped")
            concept_prompts.append(None)
            continue

        # encode_exemplars always receives a text value
        # concepts without a text prompt use the placeholder "visual"
        prompts_kwargs = {"text": concept_texts[concept_idx]}
        visual_rois = pos_rois if len(pos_rois) > 0 else neg_rois
        if len(visual_rois) == 0:
            concept_prompts.append({"ref_tile": None, "kwargs": prompts_kwargs})
            continue

        ref_tile = [int(v) for v in reference_tiles[frame_idx][concept_idx]]
        local_pos, dropped_pos = rois_to_tile(pos_rois, ref_tile)
        local_neg, dropped_neg = rois_to_tile(neg_rois, ref_tile)
        if use_tiling:
            tile_label = f", tile {tiles.index(ref_tile) + 1}" if ref_tile in tiles else ""
            log_to_java(f"      concept '{label}': visual prompts encoded on reference region "
                        f"(x={ref_tile[0]}, y={ref_tile[1]}, {ref_tile[2]}x{ref_tile[3]}{tile_label})")
        if dropped_pos + dropped_neg > 0:
            log_to_java(f"      Warning: concept '{label}': {dropped_pos} positive and {dropped_neg} negative "
                        f"visual prompt(s) outside the reference tile are ignored")
        if not concept_text_used[concept_idx] and len(local_pos) == 0:
            log_to_java(f"      concept '{label}': no usable prompt on frame {frame_idx + 1}, skipped")
            concept_prompts.append(None)
            continue

        pos_box_list, pos_point_list = split_rois(local_pos, ref_tile[3], ref_tile[2]) #ref_tile[3] = height, ref_tile[2] = width
        neg_box_list, neg_point_list = split_rois(local_neg, ref_tile[3], ref_tile[2])
        prompts_kwargs.update(box_xy1xy2_norm_list=pos_box_list, point_xy_norm_list=pos_point_list,
                              negative_boxes_list=neg_box_list, negative_points_list=neg_point_list)
        concept_prompts.append({"ref_tile": tuple(ref_tile), "kwargs": prompts_kwargs})

    # -- 3.2 encode reference tiles first, and the visual exemplars from them
    encoded_tiles = {}  # cache: (x, y, w, h) -> encoded region (reference regions only)
    exemplars_local = {}  # concept index -> exemplars used on the reference tile
    exemplars_cross = {}  # concept index -> exemplars used on the other tiles (no coordinate encoding - same as examplar_local)
    for concept_idx, setup in enumerate(concept_prompts):
        if setup is None or setup["ref_tile"] is None: #setup["ref_tile"] = txt prompt only
            continue
        ref_key = setup["ref_tile"]  # (x, y, w, h) of the reference region
        if ref_key not in encoded_tiles:
            encoded_tiles[ref_key] = detect_model.encode_image(crop_tile(img, ref_key), **imgenc_config_dict)
        enc_ref = encoded_tiles[ref_key]
        exemplars_local[concept_idx] = detect_model.encode_exemplars(
            enc_ref, **setup["kwargs"], include_coordinate_encodings=include_coordinate_encodings)
        if use_tiling:
            if include_coordinate_encodings:
                exemplars_cross[concept_idx] = detect_model.encode_exemplars(
                enc_ref, **setup["kwargs"], include_coordinate_encodings=False)
            else:
                exemplars_cross[concept_idx] = exemplars_local[concept_idx]

    # -- 3.3 detect on each tile
    frame_detections = []  # one dict per detection, coordinates in full-image pixels
    if all(setup is None for setup in concept_prompts):
        log_to_java(f"      no usable prompt on frame {frame_idx + 1}, frame skipped")
        tiles_to_process = []  # nothing to detect: avoid encoding every tile for nothing
    else:
        tiles_to_process = tiles
    for tile_idx, tile in enumerate(tiles_to_process):
        tx, ty, tw, th = tile
        if use_tiling:
            log_to_java(f"      tile {tile_idx + 1}/{n_tiles}")
        enc_img = encoded_tiles.pop(tuple(tile), None)  # reuse the encoding if this tile is a reference region
        if enc_img is None:
            enc_img = detect_model.encode_image(crop_tile(img, tile), **imgenc_config_dict)

        for concept_idx, setup in enumerate(concept_prompts):
            if setup is None:
                continue
            if setup["ref_tile"] is None:  # text only
                enc_exm = detect_model.encode_exemplars(enc_img, **setup["kwargs"])
            elif setup["ref_tile"] == tuple(tile):  # this tile is the reference region
                enc_exm = exemplars_local[concept_idx]
            else:
                enc_exm = exemplars_cross[concept_idx]

            mask_preds, box_preds, det_scores, pres_score = detect_model.generate_detections(enc_img, enc_exm)
            filtered_masks, filtered_boxes, filtered_scores, presence_score = detect_model.filter_detections(
                mask_preds, box_preds, det_scores, pres_score, confidence_threshold
            )

            n_det = filtered_masks.shape[0]
            log_to_java("      concept '{}': number of object(s) detected: {} - presence score: {}".format(
                concept_labels[concept_idx], n_det, *presence_score.tolist()))

            if not (presence_score > 0.5 and n_det > 0):
                continue

            # Extract coordinates from muggled SAM output: [[[x1, y1], [x2, y2]], [...]] (normalized to the tile)
            x1 = filtered_boxes[:, 0, 0]
            y1 = filtered_boxes[:, 0, 1]
            x2 = filtered_boxes[:, 1, 0]
            y2 = filtered_boxes[:, 1, 1]
            xywh_norm = torch.stack([x1, y1, x2 - x1, y2 - y1], dim=-1).detach().cpu().float().numpy()
            masks_bin = (filtered_masks > mask_threshold).detach().cpu().numpy().astype(np.uint8)
            scores = filtered_scores.detach().cpu().float().numpy().reshape(-1)

            for i in range(n_det):
                tile_mask = cv2.resize(masks_bin[i], (tw, th), interpolation=cv2.INTER_NEAREST).astype(bool)
                bx, by, bw, bh = xywh_norm[i]
                det = {
                    "concept": concept_idx,
                    "score": float(scores[i]),
                    "tiles": {tile_idx}, # set of tile indices the detection comes from (if detections merged)
                    "merged": False, # true if detection merged from multi tiles, tells to recompute the box from the mask
                    # box normalized to the full image
                    "box_norm": [(tx + bx * tw) / w_img, (ty + by * th) / h_img, bw * tw / w_img, bh * th / h_img],
                    "mask_cropped": None, "area": 0, "x0": 0, "y0": 0, "x1": 0, "y1": 0, # no mask for now
                }
                bbox = mask_bbox(tile_mask)
                if bbox is not None: # add mask, cropped to its bounding box
                    mx0, my0, mx1, my1 = bbox
                    det.update(mask_cropped=tile_mask[my0:my1, mx0:mx1], area=int(tile_mask[my0:my1, mx0:mx1].sum()),
                               x0=tx + mx0, y0=ty + my0, x1=tx + mx1, y1=ty + my1)
                frame_detections.append(det)

    # -- 3.4 merge detections of overlapping tiles
    if use_tiling and len(frame_detections) > 0:
        n_before = len(frame_detections)
        frame_detections = merge_tile_detections(frame_detections, tile_merge_threshold)
        log_to_java(f"      tiles merged: {n_before} -> {len(frame_detections)} object(s)")

    slice_total_detection = len(frame_detections)

    # ============================================================
    # 4. Package and send this frame's results to Java
    # ============================================================
    if slice_total_detection > 0:
        final_masks = np.zeros((slice_total_detection, h_img, w_img), dtype=np.uint8)
        final_boxes = np.empty((slice_total_detection, 4), dtype=np.float64)
        final_scores = np.empty((slice_total_detection,), dtype=np.float64)
        final_ids = np.empty((slice_total_detection,), dtype=np.int32)
        for i, det in enumerate(frame_detections):
            if det["mask_cropped"] is not None:
                final_masks[i, det["y0"]:det["y1"], det["x0"]:det["x1"]] = det["mask_cropped"]
            if det["merged"]:  # box recomputed from the merged mask
                final_boxes[i] = [det["x0"] / w_img, det["y0"] / h_img,
                                  (det["x1"] - det["x0"]) / w_img, (det["y1"] - det["y0"]) / h_img]
            else:
                final_boxes[i] = det["box_norm"]
            final_scores[i] = det["score"]
            final_ids[i] = det["concept"]

        shared_masks = appose.NDArray("uint8", final_masks.shape)
        shared_boxes = appose.NDArray("float64", final_boxes.shape)
        shared_scores = appose.NDArray("float64", final_scores.shape)
        shared_ids = appose.NDArray("int32", final_ids.shape)

        shared_masks.ndarray()[:] = final_masks
        shared_boxes.ndarray()[:] = final_boxes
        shared_scores.ndarray()[:] = final_scores
        shared_ids.ndarray()[:] = final_ids

        shm_queue.append((shared_masks, shared_boxes, shared_scores, shared_ids))

        task.update(
            message=f"   frame {frame_idx + frame_offset + 1} - number of object(s) detected: {slice_total_detection}",
            current=frame_idx + 1,
            maximum=n_frames,
            info={
                "frame_idx": frame_idx + frame_offset,
                "n_results": slice_total_detection,
                "prompts_ids": shared_ids,
                "scores": shared_scores,
                "boxes": shared_boxes,
                "masks": shared_masks
            }
        )
    else:
        task.update(
            message=f"   frame {frame_idx + frame_offset + 1} - no object detected",
            current=frame_idx + 1,
            maximum=n_frames,
            info={
                "frame_idx": frame_idx + frame_offset,
                "n_results": 0
            }
        )

log_to_java("python segmentation complete")