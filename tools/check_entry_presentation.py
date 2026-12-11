"""Inspect actual engine presents and sampled game pixels around the entrance transfer."""

import argparse
from collections import Counter
from hashlib import sha256
from itertools import pairwise
import json
from pathlib import Path
from statistics import median

from PIL import Image, ImageChops, ImageStat


REGIONS = {
    "backgroundLeft": (.04, .13, .21, .43),
    "backgroundRight": (.72, .17, .94, .51),
    "actorHair": (.31, .28, .39, .45),
    "playerSleeve": (.50, .72, .54, .84),
}


def elapsed_ms(frame):
    return frame["elapsedNanos"] / 1_000_000


def clock_ms(present):
    color = present.get("bridgeAnimationColor")
    return None if color is None else (color >> 8) & 0xFFFF


def longest_hold(frames, hashes, finish_ms):
    runs = []
    start = 0
    while start < len(frames):
        end = start + 1
        while end < len(frames) and hashes[end] == hashes[start]:
            end += 1
        if end - start > 1:
            first_ms = elapsed_ms(frames[start])
            different_ms = elapsed_ms(frames[end]) if end < len(frames) else finish_ms
            runs.append({
                "first": frames[start]["file"],
                "last": frames[end - 1]["file"],
                "phase": frames[start]["phase"],
                "identicalSamples": end - start,
                "differentPresentationIds": len({f["presentIndex"] for f in frames[start:end] if "presentIndex" in f}),
                "observedSpanMs": round(elapsed_ms(frames[end - 1]) - first_ms, 2),
                "untilNextDifferentSampleMs": round(different_ms - first_ms, 2),
            })
        start = end
    return max(runs, key=lambda run: run["untilNextDifferentSampleMs"], default=None)


def around(frames, index):
    if index < 0:
        return None
    event = frames[index]
    timestamp = elapsed_ms(event)
    near = [row for row in frames if abs(elapsed_ms(row) - timestamp) <= 350]
    gaps = [elapsed_ms(after) - elapsed_ms(before) for before, after in pairwise(near)]
    present_calls = [row["presentCallNanos"] for row in near if "presentCallNanos" in row]
    return {
        "atMs": round(timestamp, 2),
        "boundaryIntervalMs": round(timestamp - elapsed_ms(frames[index - 1]), 2) if index > 0 else None,
        "largestIntervalMs": round(max(gaps), 2) if gaps else None,
        "intervalsMs": [round(gap, 2) for gap in gaps],
        "maxPresentCallMs": round(max(present_calls) / 1_000_000, 2) if present_calls else None,
    }


def region(image, bounds):
    left, top, right, bottom = bounds
    return image.crop((int(left * image.width), int(top * image.height),
                       int(right * image.width), int(bottom * image.height)))


def measure_bridge_images(manifest, frames, by_index):
    comparisons = []
    previous = {}
    for frame in frames:
        present = by_index.get(frame.get("presentIndex"), {})
        if not present.get("bridgeDrawn"):
            previous.clear()
            continue
        with Image.open(manifest.parent / frame["file"]) as source:
            pixels = source.convert("RGB")
            current = {name: region(pixels, bounds) for name, bounds in REGIONS.items()}
        if previous and all(prior.size == current[name].size for name, prior in previous.items()):
            changes = {
                name: round(sum(ImageStat.Stat(ImageChops.difference(current[name], prior)).mean) / 3, 3)
                for name, prior in previous.items()
            }
            comparisons.append({"at": frame["file"], **changes})
        previous = current
    return comparisons


def stopped_animation_clock(before, after):
    old_clock, new_clock = clock_ms(before), clock_ms(after)
    if old_clock is None or new_clock is None:
        return False
    advance = (new_clock - old_clock) % 65536
    # The shader clock is packed as whole milliseconds. Two submillisecond presents can share a value.
    return advance >= 32768 or (advance == 0 and elapsed_ms(after) - elapsed_ms(before) > 1.5)


def inspect(manifest):
    recording = json.loads(manifest.read_text(encoding="utf-8"))
    frames = recording["frames"]
    presents = recording.get("presentations", [])
    by_index = {present["index"]: present for present in presents}
    hashes = []
    for frame in frames:
        with Image.open(manifest.parent / frame["file"]) as image:
            hashes.append(sha256(image.convert("RGBA").tobytes()).digest())
    timing = presents or frames
    blur_index = next((i for i, row in enumerate(timing) if row["phase"] == "CORRIDOR_TRANSITION"), -1)
    dimension_index = next((i for i, row in enumerate(timing) if row.get("dimension") == "femme:tavern"), -1)
    if dimension_index < 0 and not presents:
        dimension_index = next((i for i, row in enumerate(timing) if row["phase"] == "CORRIDOR_READY"), -1)
    bridge = [row for row in presents if row["bridgeDrawn"]]
    missing_clock = sum(clock_ms(row) is None for row in bridge)
    nonadvancing = [after["index"] for before, after in pairwise(bridge) if stopped_animation_clock(before, after)]
    loading = [row for row in presents if row["loadingScreen"]]
    comparisons = measure_bridge_images(manifest, frames, by_index)
    gaps = [elapsed_ms(after) - elapsed_ms(before) for before, after in pairwise(timing)]
    return {
        "capture": manifest.parent.name,
        "timingSource": "GpuSurface.present completions" if presents else "sampled PNG requests only",
        "presentationCount": len(presents),
        "sampleCount": len(frames),
        "phaseSampleCounts": dict(Counter(frame["phase"] for frame in frames)),
        "medianIntervalMs": round(median(gaps), 2) if gaps else None,
        "longestIdenticalDecodedImageRun": longest_hold(frames, hashes, recording["durationNanos"] / 1_000_000),
        "blurOnset": around(timing, blur_index),
        "dimensionSwap": around(timing, dimension_index),
        "nativeLoadingPresentations": len(loading),
        "loadingPresentationsWithoutBridge": [row["index"] for row in loading if not row["bridgeDrawn"]],
        "bridgePresentations": len(bridge),
        "bridgePresentationsMissingAnimationClock": missing_clock,
        "nonadvancingBridgePresentationIds": nonadvancing,
        "bridgeImageComparisons": comparisons,
    }


def verify(result):
    if not result["presentationCount"]:
        raise ValueError("No native-present telemetry; this capture can only establish an image-sampling baseline")
    if result["blurOnset"] is None or result["dimensionSwap"] is None:
        raise ValueError("Capture did not include blur onset and the actual destination dimension")
    if result["loadingPresentationsWithoutBridge"]:
        raise ValueError("Native dimension loading was presented without the guide bridge")
    if result["bridgePresentationsMissingAnimationClock"] or result["nonadvancingBridgePresentationIds"]:
        raise ValueError("The bridge did not supply an advancing shader clock on every present")
    samples = result["bridgeImageComparisons"]
    if samples and not any(max(delta["backgroundLeft"], delta["backgroundRight"]) > .03 for delta in samples):
        raise ValueError("Sampled loading backgrounds stayed static despite separate engine presents")
    if any(max(delta["actorHair"], delta["playerSleeve"]) > 2 for delta in samples):
        raise ValueError("The kept hair or first-person sleeve region moved with the background")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", type=Path, help="An entry session directory or its frames.json manifest")
    parser.add_argument("--verify", action="store_true", help="Require motion and held-foreground evidence when observable")
    args = parser.parse_args()
    manifest = args.capture / "frames.json" if args.capture.is_dir() else args.capture
    try:
        result = inspect(manifest)
        print(json.dumps(result, indent=2))
        if args.verify:
            verify(result)
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f"Entry evidence check failed: {error}\n")


if __name__ == "__main__":
    main()
