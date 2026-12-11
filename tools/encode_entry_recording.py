"""Encode a client-gametest framebuffer capture and its optional OpenAL mix."""

import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import NamedTemporaryFile


ROUTES = {
    "round": ({"TURN_PREVIEW", "TURN_SHUFFLE", "WAIT_PLAYER_PICK", "DRINK_ANIMATION",
               "SCORE_LEFT", "SCORE_RIGHT", "SCORE_RETURN"}, "round-presentation.mp4"),
    "high-score": ({"SCORE_LEFT", "SCORE_RIGHT", "SCORE_RETURN", "FEMME_DEFEAT"}, "score-bells-and-fall.mp4"),
    "entry": ({"HAND_GUIDE", "CORRIDOR_TRANSITION", "CORRIDOR_TRAVEL"}, "entry-guide.mp4"),
    "event": ({"EVENT_REVEAL", "WAIT_EVENT_CONFIRM", "TURN_PREVIEW", "TURN_SHUFFLE",
               "WAIT_CUP_ACTION", "WAIT_LIGHT_PICK", "WAIT_PLAYER_PICK", "FEMME_PICK"}, "turn-event.mp4"),
    "motion": ({"DEBUG_PREVIEW"}, "femme-02-loop.mp4"),
    "exit": ({"DOOR_BLOCK", "HAND_GUIDE_BACK", "BAR_FREE_ROAM"}, "exit-glitch.mp4"),
    "ambience": ({"BAR_FREE_ROAM"}, "tavern-ambience.mp4"),
}
FRAME_NAME = re.compile(r"frame-\d+\.png\Z")
MOTION_FRAME_NAME = re.compile(r"frame-\d+\.(?:pam|png)\Z")


def find_manifest(capture, route):
    manifest = capture / "frames.json"
    if manifest.is_file():
        return manifest
    choices = [file for file in capture.glob(f"{route}-*/frames.json") if file.is_file()]
    if not choices:
        raise ValueError(f"No completed recording in {capture}")
    return max(choices, key=lambda file: file.stat().st_mtime_ns)


def concat_timing(manifest, route, recording):
    frames = recording["frames"]
    if recording.get("route", "entry") != route:
        raise ValueError(f"Recording route is {recording.get('route', 'entry')!r}, expected {route!r}")
    missing = ROUTES[route][0] - {frame["phase"] for frame in frames}
    if len(frames) < 2 or missing:
        raise ValueError(f"Incomplete {route} recording. Missing phases: {', '.join(sorted(missing))}")
    times = [frame["elapsedNanos"] for frame in frames]
    end = recording["durationNanos"]
    if times[0] < 0 or any(before >= after for before, after in zip(times, times[1:])) or end <= times[-1]:
        raise ValueError("Invalid frame timestamps")
    frame_name = MOTION_FRAME_NAME if route == "motion" else FRAME_NAME
    concat = ["ffconcat version 1.0"]
    for index, (frame, begin, finish) in enumerate(zip(frames, times, [*times[1:], end])):
        name = frame["file"]
        if not frame_name.fullmatch(name) or not (manifest.parent / name).is_file():
            raise ValueError(f"Invalid or missing image {name}")
        interval = finish - begin
        if index == len(frames) - 1:
            # Make the duplicated final still land one clock tick before the
            # end. MP4 otherwise gives the last real frame a one-tick hold.
            interval -= min(interval // 2, 1_000_000)
        concat.extend([f"file '{name}'", "option framerate 1000", f"duration {interval / 1e9:.6f}"])
    concat.extend([f"file '{frames[-1]['file']}'", "option framerate 1000"])
    return "\n".join(concat) + "\n", (end - times[0]) / 1e9


def mixer_input(recording):
    audio = recording.get("audio")
    if audio is None:
        return None
    wav = Path(audio["wav"])
    if audio["startNanos"] < 0 or not wav.is_file():
        raise ValueError(f"OpenAL capture is missing or was not synchronized: {wav}")
    offset = (audio["startNanos"] + recording["frames"][0]["elapsedNanos"]) / 1e9
    return wav.resolve(), offset


def encode(manifest, output, ffmpeg, route, mute=False):
    recording = json.loads(manifest.read_text(encoding="utf-8"))
    concat, duration = concat_timing(manifest, route, recording)
    audio = None if mute else mixer_input(recording)
    output.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(mode="w", encoding="ascii", dir=manifest.parent, prefix="timing-",
                            suffix=".ffconcat", delete=False) as timing_file:
        timing_file.write(concat)
        timing = Path(timing_file.name)
    with NamedTemporaryFile(dir=output.parent, prefix=f"{route}-pending-", suffix=".mp4", delete=False) as temp_movie:
        pending = Path(temp_movie.name)
    try:
        inputs = ["-f", "concat", "-safe", "0", "-i", timing.name]
        stream_options = ["-an"]
        if audio is not None:
            wav, offset = audio
            inputs.extend(["-ss", f"{offset:.9f}", "-i", str(wav)])
            stream_options = ["-map", "0:v:0", "-map", "1:a:0", "-c:a", "aac", "-b:a", "192k"]
        subprocess.run(
            [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *inputs,
             "-t", f"{duration:.6f}", "-fps_mode", "vfr", *stream_options,
             "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2", "-c:v", "libx264", "-crf", "19",
             "-bf", "0", "-pix_fmt", "yuv420p", "-video_track_timescale", "1000",
             "-movflags", "+faststart", str(pending)],
            check=True,
            cwd=manifest.parent,
        )
        if pending.stat().st_size == 0:
            raise ValueError("FFmpeg produced no video")
        pending.replace(output)
    finally:
        timing.unlink(missing_ok=True)
        pending.unlink(missing_ok=True)
    return duration, audio is not None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", choices=ROUTES, default="entry")
    parser.add_argument("--capture", type=Path,
                        help="A recording session or its parent directory")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--mute", action="store_true", help="Encode only the framebuffer even if a game mix exists")
    args = parser.parse_args()
    ffmpeg = shutil.which("ffmpeg")
    if ffmpeg is None:
        parser.error("ffmpeg is not available on PATH")
    capture = args.capture or Path(f"build/run/clientGameTest/{args.route}-recording")
    output = args.output or Path("femme-motion-study/verification/minecraft") / ROUTES[args.route][1]
    try:
        manifest = find_manifest(capture.resolve(), args.route)
        duration, has_audio = encode(manifest, output.resolve(), ffmpeg, args.route, args.mute)
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Minecraft recording could not be encoded: {error}\n")
    audio_description = "with native game audio" if has_audio else "without audio"
    print(f"Saved {duration:.2f}s of Minecraft framebuffer video {audio_description} to {output}")


if __name__ == "__main__":
    main()

