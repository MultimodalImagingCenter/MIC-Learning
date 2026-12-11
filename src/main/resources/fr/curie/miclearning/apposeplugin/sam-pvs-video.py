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
from collections import defaultdict, deque
from muggled_sam.make_sam import make_sam_from_state_dict
from muggled_sam.demo_helpers.video_data_storage import SAMVideoMemoryBank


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

def split_prompts_into_parts(box_list, fg_point_list):
    """
    SAM accepts at most one box per mask, so an object prompted with several boxes is split into
    parts, each segmented on its own: one part per box (with the positive points inside it),
    plus one part for the positive points outside every box.
    Returns a list of (box_list, fg_point_list) ; a single entry when there is at most one box.
    """
    if len(box_list) <= 1:
        return [(box_list, fg_point_list)]

    points_per_box = [[] for _ in box_list]
    loose_points = []
    # split points an associate them with the boxes they're inside of
    for point in fg_point_list:
        for box_idx, ((x1, y1), (x2, y2)) in enumerate(box_list):
            if x1 <= point[0] <= x2 and y1 <= point[1] <= y2:
                points_per_box[box_idx].append(point)
                break
        else:
            loose_points.append(point)

    parts = [([box], points) for box, points in zip(box_list, points_per_box)]
    if loose_points:
        parts.append(([], loose_points))
    return parts

def polygon_to_mask(flat_xy, img_height, img_width):
    """flat [x0,y0,x1,y1,...] pixel polygon -> HxW uint8 mask (1 = inside)."""
    points = np.asarray(flat_xy, dtype=np.float64).reshape(-1, 2) # [[x0,y0], [x1,y1], ...] # point coordinates comes from roi.getFloatPolygon() (gives the outline as float values)
    points_int32 = np.round(points).astype(np.int32) # cv2.fillPoly only accepts int32 points. Converting floats with astype also truncates (12.9 → 12), so round first.
    mask = np.zeros((img_height, img_width), dtype=np.uint8)    # create empty image with dims HxW
    cv2.fillPoly(mask, [points_int32], color=1)
    return mask

MASK_LOGIT = 10.0  # +/- logit value for user masks: sigmoid(10) ~ 0.99995 = "certainly object"

def binary_mask_to_logits(mask_uint8, target_hw):
    """resize (INTER_AREA, pixel kept if >= half covered) to target_hw, return a 1x1xHxW float tensor of +10 / -10."""
    # SAM's own masks are logits (>0 = object). Converting the user mask to the same form lets it be merged with model masks (amax = union)
    target_h, target_w = target_hw
    # cv2.resize takes (width, height), the reverse of numpy's (height, width)
    # # INTER_AREA averages all the source pixels that fall into each output pixel
    resized = cv2.resize(mask_uint8.astype(np.float32), (target_w, target_h), interpolation=cv2.INTER_AREA) # convert mask to float before resizing -> the resized values are fractions
    logits = np.where(resized >= 0.5, MASK_LOGIT, -MASK_LOGIT).astype(np.float32)
    # HxW -> 1x1xHxW (batch, mask index, H, W) ([None, None] adds the 2 axis)
    return torch.from_numpy(logits)[None, None].to(device=device, dtype=dtype)


decoder_hw = None  # mask decoder output size (H, W): constant for a run (same frame size and image encoding config)

def get_decoder_hw(encoded_img):
    """Mask decoder output size, found once by running the decoder with a dummy point (works for every SAM version)."""
    global decoder_hw
    if decoder_hw is None:
        probe_mask, _ = track_model.encode_prompt_memory(encoded_img, None, [(0.5, 0.5)], None)
        decoder_hw = tuple(probe_mask.shape[-2:])
    return decoder_hw


def refine_with_negative_points(encoded_img, mask_logits, neg_point_list):
    """
    Let SAM remove the regions around negative points from a user mask:
     1/ SAM re-segments with the mask as hint
     2/ the intersection (min of logits) keeps only what is inside both (initial mask and result of re-sgmentation
    """
    refined_mask, _ = track_model.encode_prompt_memory(encoded_img, None, None, neg_point_list, mask_hint=mask_logits)
    return torch.minimum(mask_logits, refined_mask)

# ============================================================
# 1. Build SAM model (SAM2 or SAM3 - detected automatically from the checkpoint)
# ============================================================
device, dtype = "cpu", torch.float32
if torch.cuda.is_available():
    device, dtype = "cuda", torch.bfloat16
log_to_java(f"loading model, using device: {device}...")

sam_core = make_sam_from_state_dict(modelPath)
track_model = sam_core.get_tracking_context()
track_model.to(device=device, dtype=dtype)

# ============================================================
# 2. Prepare prediction inputs
# ============================================================
# -- 2.1 pre process input video
log_to_java("pre processing images...")
video_input = videoInput
narr = video_input.ndarray()

# fix dimension order (from (B,H,W,C) rgb to (B,H,W,C) bgr)
images_bgr = narr[..., ::-1]
n_frames_to_process, h_img, w_img = images_bgr.shape[:3]
images_bgr = np.ascontiguousarray(images_bgr).astype(np.uint8)

# -- 2.2 parameters
mask_score_threshold = maskScoreThreshold
max_side_length = maxSideLength
max_side_length = None if (max_side_length is None or max_side_length <= 0) else max_side_length
n_frames_in_memory = nFramesInMemory
tracking_score_threshold = trackingScoreThreshold
imgenc_config_dict = {"max_side_length": max_side_length, "use_square_sizing": True}
frame_offset = frameOffset # first frame's original (absolute) index, only to report frame indices in their original numbering

# -- 2.3 frame index and bidirectionality (indexed with the first frame as 0)
bidirectional = biDirectional
first_frame_index = 0
prompt_frame_index = promptFrame # start frame: tracking starts here, forward and (if bidirectional) backward
last_frame_index = lastFrame

# -- 2.4 sparse per-frame, per-object prompts
# received as {"<frame_idx>": {"<object_idx>": {"positive_rois": [...], "negative_rois": [...], "positive_masks": [...], "negative_masks": [...]}}}
frame_prompts_raw = framePrompts
frame_prompts = {
    int(frame_key): {int(obj_key): obj_rois for obj_key, obj_rois in per_object.items()}
    for frame_key, per_object in frame_prompts_raw.items()
}

# ============================================================
# 3. Per-frame helper: package one frame's results and send them to java
# ============================================================

# queue for storing results arrays while Java retrieves it
shm_queue = deque(maxlen=10)

def package_and_send_frame_results(frame_idx, masks_uint8_list, boxes_xywh_norm_list, scores_list, ids_list, progress_index):
    """
    Wrap one frame's detections as shared-memory appose.NDArrays and report them back to Java via
    task.update. `ids_list` holds each detection's Java-assigned object index (stable tracking
    identity - not python's dict iteration order).
    """
    n_obj = len(masks_uint8_list)
    if n_obj == 0:
        task.update(
            message=f"   frame {frame_idx + frame_offset + 1} - no object tracked",
            current=progress_index + 1,
            maximum=n_frames_to_process,
            info={"frame_idx": frame_idx + frame_offset, "n_results": 0}
        )
        return n_obj

    # Boxes
    boxes_np = np.array([[float(v) for v in box] for box in boxes_xywh_norm_list], dtype='float64')
    shared_boxes = appose.NDArray("float64", boxes_np.shape)
    shared_boxes.ndarray()[:] = boxes_np

    # Masks (resized up to the full frame size for transmission)
    masks_uint8_resized = [cv2.resize(mask, (w_img, h_img), interpolation=cv2.INTER_NEAREST)
                            for mask in masks_uint8_list]
    masks_np = np.array(masks_uint8_resized, dtype='uint8')
    shared_masks = appose.NDArray("uint8", masks_np.shape)
    shared_masks.ndarray()[:] = masks_np

    # Scores
    scores_np = np.array([float(s) for s in scores_list], dtype='float64')
    shared_scores = appose.NDArray("float64", scores_np.shape)
    shared_scores.ndarray()[:] = scores_np

    # object IDs (java-assigned tracking identity, stable across frames)
    ids_np = np.array(ids_list, dtype='int32')
    shared_ids = appose.NDArray("int32", ids_np.shape)
    shared_ids.ndarray()[:] = ids_np

    shm_queue.append((shared_boxes, shared_masks, shared_scores, shared_ids))

    task.update(
        message=f"   frame {frame_idx + frame_offset + 1} - number of object(s) tracked: {n_obj}",
        current=progress_index + 1,
        maximum=n_frames_to_process,
        info={
            "frame_idx": frame_idx + frame_offset,
            "n_results": n_obj,
            "object_ids": shared_ids,
            "scores": shared_scores,
            "boxes": shared_boxes,
            "masks": shared_masks,
        }
    )
    return n_obj


# ============================================================
# 4. Per-frame helpers: register prompts, advance tracking
# ============================================================
# In each pass, objects register themselves on whichever frame their own first prompt appears
# (defaultdict), and a later prompt for an already-tracked object simply adds another
# prompt-memory encoding (refinement) without resetting its tracking memory

def register_prompts(encoded_img, frame_idx, memory_dicts):
    """
    Register new/refining prompts for every object prompted on this frame, into every memory bank
    of `memory_dicts` (both banks on the start frame, which seeds the forward and backward passes).
    """
    prompts_at_frame = frame_prompts.get(frame_idx)
    if prompts_at_frame:
        for obj_idx, obj_prompts_raw in prompts_at_frame.items():
            pos_box_list, pos_point_list = split_rois(obj_prompts_raw.get("positive_rois", []), h_img, w_img)
            pos_mask_list= [polygon_to_mask(p, h_img, w_img) for p in obj_prompts_raw.get("positive_masks", [])]
            _, neg_point_list = split_rois(obj_prompts_raw.get("negative_rois", []), h_img, w_img) # negative rectangle prompts are dropped here
            # case 1: only negative points
            if len(pos_box_list) == 0 and len(pos_point_list) == 0 and len(pos_mask_list) == 0:
                # negative-only prompt: refine the current tracked mask (given as mask hint),
                #  only possible for an already tracked object
                if len(neg_point_list) == 0 or not any(obj_idx in memory_dict for memory_dict in memory_dicts):
                    log_to_java(f"object {obj_idx}: no usable positive prompt on frame {frame_idx + frame_offset + 1} - skipped")
                    continue
                log_to_java(f"refining object {obj_idx} with negative prompts (frame {frame_idx + frame_offset + 1})")
                for memory_dict in memory_dicts:
                    if obj_idx not in memory_dict:
                        continue
                    tracked_mask, _, _, _ = track_model.step_video_masking(
                        encoded_img, **memory_dict[obj_idx]
                    )
                    _, init_mem = track_model.encode_prompt_memory(
                        encoded_img, None, None, neg_point_list, mask_hint=tracked_mask
                    )
                    memory_dict[obj_idx].store_prompt_result(init_mem)
                continue

            # case 2: at least one positive prompt
            log_to_java(f"registering prompt for object {obj_idx} (frame {frame_idx + frame_offset + 1})")
            parts = split_prompts_into_parts(pos_box_list, pos_point_list) if (pos_box_list or pos_point_list) else []

            # case 2-1: only one ROI part and no mask
            if len(parts) == 1 and len(pos_mask_list) == 0:
                obj_prompts = {
                    "box_xy1xy2_norm_list": pos_box_list,
                    "fg_xy_norm_list": pos_point_list,
                    "bg_xy_norm_list": neg_point_list,
                }
                _, init_mem = track_model.encode_prompt_memory(encoded_img, **obj_prompts)

            # case 2-2: multiple roi parts and/or masks
            else:
                # several boxes and/or user masks: each box/point part is segmented by SAM, user masks are
                # used as drawn (minus negative points); the object's prompt memory is built from the union
                part_masks = []
                for part_box_list, part_point_list in parts:
                    part_mask, _ = track_model.encode_prompt_memory(
                        encoded_img,
                        box_xy1xy2_norm_list=part_box_list,
                        fg_xy_norm_list=part_point_list,
                        bg_xy_norm_list=neg_point_list,
                    )
                    part_masks.append(part_mask)

                if pos_mask_list:
                    # user masks at the decoder size: same shape as SAM's part masks and the size SAM expects for a mask hint
                    target_hw = get_decoder_hw(encoded_img)
                    # merge user masks
                    user_masks = torch.stack([binary_mask_to_logits(mask, target_hw) for mask in pos_mask_list]).amax(dim=0) # max of mask logits = union of the masks
                    # re-segment with negative points, if any
                    if neg_point_list:
                        user_masks = refine_with_negative_points(encoded_img, user_masks, neg_point_list)
                    part_masks.append(user_masks)

                # merge results from box/points and polygon
                merged_mask = torch.stack(part_masks).amax(dim=0)  # max of mask logits = union of the masks
                if not (merged_mask > 0).any():
                    log_to_java(f"object {obj_idx}: empty prompt mask on frame {frame_idx + frame_offset + 1} - skipped")
                    continue
                init_mem = track_model.encode_prompt_memory_from_mask(encoded_img, merged_mask)
            for memory_dict in memory_dicts:
                memory_dict[obj_idx].store_prompt_result(init_mem)


def track_and_collect(encoded_img, frame_idx, memory_dict, extra_memory_dicts=()):
    """
    Advance tracking on this frame for every object currently known in `memory_dict` (objects
    prompted for the first time later in the pass simply aren't in it yet, so they are skipped).
    Frame memory encodings are also stored into `extra_memory_dicts` (start frame: seeds the backward pass).
    Returns the frame's (masks, boxes, scores, ids) lists.
    """
    masks_uint8_on_frame = []
    boxes_xywh_norm_on_frame = []
    scores_on_frame = []
    ids_on_frame = []

    for obj_idx, obj_memory in memory_dict.items():
        masks_bnhw, ious_bn, ptrs_bnc, obj_score_b = track_model.step_video_masking(
            encoded_img, **obj_memory
        )

        # Skip storage for bad results (often due to occlusion) - tracking still continues next frame
        obj_score_float = float(obj_score_b)
        if obj_score_float < tracking_score_threshold:
            log_to_java(f"object {obj_idx}: low tracking score on frame {frame_idx + frame_offset + 1} - skipping output")
            continue

        # Store 'recent' memory encodings from current frame (helps track objects with changing appearance)
        encoded_mem = track_model.encode_frame_memory(encoded_img, masks_bnhw, ptrs_bnc, obj_score_b)
        obj_memory.store_frame_result(encoded_mem)
        for extra_memory_dict in extra_memory_dicts: # only used to register start frame result in the backward memory bank (if backward)
            extra_memory_dict[obj_idx].store_frame_result(encoded_mem)

        mask_uint8 = (masks_bnhw > mask_score_threshold).byte().cpu().numpy().squeeze()

        # bounding box from the mask (the tracking API only returns a mask, no box)
        contours_list, _ = cv2.findContours(mask_uint8, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        if len(contours_list) == 0:
            continue  # no usable contour this frame for this object - tracking continues next frame
        box_x, box_y, box_w, box_h = cv2.boundingRect(np.vstack(contours_list))  # spans every part of the object
        mask_h, mask_w = mask_uint8.shape
        box_xywh_norm = [box_x / mask_w, box_y / mask_h, box_w / mask_w, box_h / mask_h]

        masks_uint8_on_frame.append(mask_uint8)
        boxes_xywh_norm_on_frame.append(box_xywh_norm)
        scores_on_frame.append(obj_score_float)
        ids_on_frame.append(obj_idx)

    return masks_uint8_on_frame, boxes_xywh_norm_on_frame, scores_on_frame, ids_on_frame


# ============================================================
# 5. Make predictions
# ============================================================
# Two independent passes, each one a normal forward tracking for the model: start frame -> last
# frame (forward), then start frame -> first frame (backward, if bidirectional). Prompts between the
# start and last frames refine the forward pass, prompts between the start and first frames refine
# the backward pass.
log_to_java("running prediction...")

memory_per_obj_dict_forward = defaultdict(lambda: SAMVideoMemoryBank(max_frame_memory=n_frames_in_memory))
memory_per_obj_dict_backward = defaultdict(lambda: SAMVideoMemoryBank(max_frame_memory=n_frames_in_memory))
total_detection = 0
index = 0  # number of frames processed so far (progress counter: backward frames come after the forward ones)

# -- 5.1 start frame: processed (and sent) once, its prompts and tracking results seed both passes
start_memory_dicts = [memory_per_obj_dict_forward]
if bidirectional:
    start_memory_dicts.append(memory_per_obj_dict_backward)
encoded_img = track_model.encode_image(images_bgr[prompt_frame_index], **imgenc_config_dict)
register_prompts(encoded_img, prompt_frame_index, start_memory_dicts)
frame_results = track_and_collect(encoded_img, prompt_frame_index, memory_per_obj_dict_forward, start_memory_dicts[1:])
total_detection += package_and_send_frame_results(prompt_frame_index, *frame_results, index)
index += 1

# -- 5.2 propagate frame by frame - forward, then backward if bidirectional
passes = [(range(prompt_frame_index + 1, last_frame_index + 1), memory_per_obj_dict_forward)]
if bidirectional:
    passes.append((range(prompt_frame_index - 1, first_frame_index - 1, -1), memory_per_obj_dict_backward))

for frame_id_list, memory_dict in passes:
    for frame_idx in frame_id_list:
        # Encode frame data (shared for all objects)
        encoded_img = track_model.encode_image(images_bgr[frame_idx], **imgenc_config_dict)
        register_prompts(encoded_img, frame_idx, [memory_dict])
        frame_results = track_and_collect(encoded_img, frame_idx, memory_dict)
        total_detection += package_and_send_frame_results(frame_idx, *frame_results, index)
        index += 1

log_to_java("python segmentation complete")