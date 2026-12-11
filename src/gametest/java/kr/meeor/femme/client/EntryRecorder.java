package kr.meeor.femme.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Captures scripted routes from the game's own framebuffer in client gametests. */
public final class EntryRecorder {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/entry-recorder");
    private static final long MIN_FRAME_NANOS = 40_000_000L;
    private static final long MOTION_FRAME_NANOS = 16_666_667L;
    private static final double START_GUIDE_SECONDS = 0.72;
    private static final double END_CORRIDOR_SECONDS = 2.25;
    private static final long AMBIENCE_DURATION_NANOS = 2_500_000_000L;
    private static final int MAX_PENDING_FRAMES = 4;
    private static final int MAX_PENDING_MOTION_FRAMES = 12;
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean ROUND_REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean EXIT_REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean AMBIENCE_REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean HIGH_SCORE_REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean EVENT_REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean MOTION_REGISTERED = new AtomicBoolean();
    private static volatile EntryRecorder entryRecorder;
    private static volatile EntryRecorder motionRecorder;

    private enum Route {
        ENTRY("entry"), EXIT("exit"), AMBIENCE("ambience"), ROUND("round"), HIGH_SCORE("high-score"), EVENT("event"), MOTION("motion");

        final String id;

        Route(String id) {
            this.id = id;
        }

        boolean starts(String phase, double seconds) {
            return switch (this) {
                case ROUND -> "TURN_SETUP".equals(phase);
                case EVENT -> "EVENT_REVEAL".equals(phase);
                case HIGH_SCORE -> "SCORE_LEFT".equals(phase);
                case MOTION -> "DEBUG_PREVIEW".equals(phase);
                case ENTRY -> "HAND_GUIDE".equals(phase) && seconds >= START_GUIDE_SECONDS;
                case EXIT -> "DOOR_BLOCK".equals(phase);
                case AMBIENCE -> "BAR_FREE_ROAM".equals(phase);
            };
        }

        boolean includes(String phase, double seconds) {
            return switch (this) {
                case ROUND -> switch (phase) {
                    case "TURN_SETUP", "TURN_PREVIEW", "WAIT_TURN_CONFIRM", "TURN_SHUFFLE", "WAIT_CUP_ACTION",
                         "WAIT_LIGHT_PICK", "WAIT_PLAYER_PICK", "FEMME_PICK",
                         "DRINK_ANIMATION", "SCORE_LEFT", "SCORE_RIGHT", "SCORE_RETURN" -> true;
                    default -> false;
                };
                case HIGH_SCORE -> switch (phase) {
                    case "SCORE_LEFT", "SCORE_RIGHT", "SCORE_RETURN", "FEMME_DEFEAT" -> true;
                    case "BAR_FREE_ROAM" -> seconds <= 0.35;
                    default -> false;
                };
                case EVENT -> switch (phase) {
                    case "EVENT_REVEAL", "WAIT_EVENT_CONFIRM", "TURN_SETUP", "TURN_PREVIEW", "WAIT_TURN_CONFIRM",
                         "TURN_SHUFFLE", "WAIT_CUP_ACTION", "WAIT_LIGHT_PICK", "WAIT_PLAYER_PICK", "FEMME_PICK" -> true;
                    case "DRINK_ANIMATION" -> seconds <= .5;
                    default -> false;
                };
                case ENTRY -> switch (phase) {
                        case "HAND_GUIDE", "CORRIDOR_TRANSITION", "CORRIDOR_READY" -> true;
                        case "CORRIDOR_TRAVEL" -> seconds <= END_CORRIDOR_SECONDS;
                        default -> false;
                    };
                case EXIT -> switch (phase) {
                        case "DOOR_BLOCK", "HAND_GUIDE_BACK" -> true;
                        case "BAR_FREE_ROAM" -> seconds <= 0.65;
                        default -> false;
                    };
                case AMBIENCE -> "BAR_FREE_ROAM".equals(phase);
                case MOTION -> "DEBUG_PREVIEW".equals(phase);
            };
        }
    }

    private final Route route;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("femme-entry-recorder").factory());
    private final AtomicInteger pending = new AtomicInteger();
    private final List<Frame> frames = new ArrayList<>();
    private final List<Presentation> presentations = new ArrayList<>();
    private Path directory;
    private Audio audio;
    private long firstNanos;
    private long lastNanos;
    private long nextMotionFrameNanos;
    private volatile long endNanos;
    private int sequence;
    private boolean reportedFailure;
    private boolean bridgeDrawn;
    private Integer bridgeAnimationColor;
    private long presentingSince;

    private EntryRecorder(Route route) {
        this.route = route;
    }

    static void install() {
        installOnce(Route.ENTRY, REGISTERED);
        installOnce(Route.ROUND, ROUND_REGISTERED);
    }

    static void installExit() {
        installOnce(Route.EXIT, EXIT_REGISTERED);
    }

    static void installAmbience() {
        installOnce(Route.AMBIENCE, AMBIENCE_REGISTERED);
    }

    static void installHighScore() {
        installOnce(Route.HIGH_SCORE, HIGH_SCORE_REGISTERED);
    }

    static void installEvent() {
        installOnce(Route.EVENT, EVENT_REGISTERED);
    }

    static void installMotion() {
        installOnce(Route.MOTION, MOTION_REGISTERED);
    }

    private static void installOnce(Route route, AtomicBoolean registered) {
        if (registered.compareAndSet(false, true)) {
            EntryRecorder recorder = new EntryRecorder(route);
            if (route == Route.ENTRY) entryRecorder = recorder;
            else if (route == Route.MOTION) motionRecorder = recorder;
            else ClientTickEvents.END_CLIENT_TICK.register(recorder::tick);
        }
    }

    public static void beginNativeFrame() {
        EntryRecorder entry = entryRecorder;
        if (entry != null && entry.endNanos == 0) {
            entry.bridgeDrawn = false;
            entry.bridgeAnimationColor = null;
        }
    }

    public static void markBridgeDrawn() {
        EntryRecorder entry = entryRecorder;
        if (entry != null && entry.endNanos == 0) entry.bridgeDrawn = true;
    }

    public static void markBridgeAnimation(int color) {
        EntryRecorder entry = entryRecorder;
        if (entry != null && entry.endNanos == 0 && (color & 255) != 0) entry.bridgeAnimationColor = color;
    }

    public static void beginPresent() {
        EntryRecorder entry = entryRecorder;
        if (entry != null && entry.endNanos == 0) entry.presentingSince = System.nanoTime();
        EntryRecorder motion = motionRecorder;
        if (motion != null && motion.endNanos == 0) motion.presentingSince = System.nanoTime();
    }

    public static void observePresent(Minecraft client) {
        EntryRecorder entry = entryRecorder;
        if (entry != null && entry.endNanos == 0) entry.capture(client, true);
        EntryRecorder motion = motionRecorder;
        if (motion != null && motion.endNanos == 0) motion.capture(client, true);
    }

    private void tick(Minecraft client) {
        if (endNanos != 0 || client.player == null || client.level == null) return;
        capture(client, false);
    }

    private void capture(Minecraft client, boolean presented) {
        FemmeSnapshot state = FemmeClient.snapshot();
        String phase = state.phase();
        double elapsed = state.seconds();
        long now = System.nanoTime();
        if (directory == null) {
            if (!route.starts(phase, elapsed)) return;
            try {
                Path root = client.gameDirectory.toPath().resolve(route.id + "-recording");
                Files.createDirectories(root);
                directory = Files.createDirectory(root.resolve(route.id + "-" + System.currentTimeMillis()));
                firstNanos = now;
                audio = mixerAudioAt(firstNanos);
                LOGGER.info("Recording native {} game frames to {}", route.id, directory.toAbsolutePath());
            } catch (IOException e) {
                LOGGER.warn("Could not create entry recording directory", e);
                stop(now);
                return;
            }
        }
        if (!route.includes(phase, elapsed) || route == Route.AMBIENCE && now - firstNanos >= AMBIENCE_DURATION_NANOS) {
            stop(now);
            return;
        }
        Integer presentIndex = null;
        if (presented) {
            presentIndex = presentations.size() + 1;
            presentations.add(new Presentation(presentIndex, now - firstNanos, Math.max(0, now - presentingSince), phase, elapsed,
                    client.gui.screen() instanceof LevelLoadingScreen, client.gameRenderer.gameRenderState().shouldRenderLevel,
                    bridgeDrawn, bridgeDrawn ? bridgeAnimationColor : null,
                    client.level == null ? "" : client.level.dimension().identifier().toString()));
        }
        boolean motion = route == Route.MOTION;
        int capacity = motion ? MAX_PENDING_MOTION_FRAMES : MAX_PENDING_FRAMES;
        if (pending.get() >= capacity || !captureDue(now, motion)) return;
        pending.incrementAndGet();
        int frame = ++sequence;
        String filename = String.format(Locale.ROOT, "frame-%05d.%s", frame, motion ? "pam" : "png");
        Frame metadata = new Frame(filename, now - firstNanos, phase, elapsed, presentIndex);
        try {
            Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> writer.execute(() -> {
                try (image) {
                    Path destination = directory.resolve(filename);
                    if (motion) writeMotionFrame(image, destination);
                    else image.writeToFile(destination);
                    frames.add(metadata);
                } catch (IOException e) {
                    LOGGER.warn("Could not save {}", filename, e);
                } finally {
                    pending.decrementAndGet();
                    writeManifestIfComplete();
                }
            }));
        } catch (RuntimeException e) {
            pending.decrementAndGet();
            if (!reportedFailure) LOGGER.warn("Could not acquire a game framebuffer for the entry recording", e);
            reportedFailure = true;
        }
    }

    private boolean captureDue(long now, boolean motion) {
        if (!motion) {
            if (now - lastNanos < MIN_FRAME_NANOS) return false;
            lastNanos = now;
            return true;
        }
        if (nextMotionFrameNanos == 0) nextMotionFrameNanos = now;
        if (now < nextMotionFrameNanos) return false;
        // A late present takes the current slot without pushing every later slot back with it.
        long elapsedSlots = (now - nextMotionFrameNanos) / MOTION_FRAME_NANOS + 1;
        nextMotionFrameNanos += elapsedSlots * MOTION_FRAME_NANOS;
        return true;
    }

    private static void writeMotionFrame(NativeImage image, Path destination) throws IOException {
        int width = image.getWidth();
        int height = image.getHeight();
        ByteBuffer pixels = image.getPixelBytes();
        if (pixels.remaining() != (long) width * height * 4) {
            throw new IOException("Motion framebuffer is not packed RGBA");
        }
        String header = "P7\nWIDTH " + width + "\nHEIGHT " + height + "\nDEPTH 4\nMAXVAL 255\nTUPLTYPE RGB_ALPHA\nENDHDR\n";
        ByteBuffer[] frame = {ByteBuffer.wrap(header.getBytes(StandardCharsets.US_ASCII)), pixels};
        try (var output = FileChannel.open(destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            while (pixels.hasRemaining()) output.write(frame);
        }
    }

    private void stop(long now) {
        endNanos = now;
        try {
            writer.execute(this::writeManifestIfComplete);
        } catch (RejectedExecutionException alreadyCompleted) {
            // The last pending frame can finish the manifest on the writer thread first.
        }
    }

    private void writeManifestIfComplete() {
        if (endNanos == 0 || pending.get() != 0 || writer.isShutdown()) return;
        try {
            if (directory != null && !frames.isEmpty()) {
                frames.sort(Comparator.comparingLong(Frame::elapsedNanos));
                Recording recording = new Recording(route.id, endNanos - firstNanos, frames, audio,
                        route == Route.ENTRY || route == Route.MOTION ? List.copyOf(presentations) : null);
                String json = new GsonBuilder().setPrettyPrinting().create().toJson(recording);
                Files.writeString(directory.resolve("frames.json"), json);
                LOGGER.info("{} recording finished with {} framebuffer frames at {}", route.id, frames.size(),
                        directory.toAbsolutePath().resolve("frames.json"));
            }
        } catch (IOException e) {
            LOGGER.warn("Could not save entry capture timings", e);
        } finally {
            writer.shutdown();
        }
    }

    private static Audio mixerAudioAt(long time) {
        String configured = System.getenv("FEMME_CAPTURE_WAVE");
        if (configured == null || configured.isBlank()) return null;
        Path wav = Path.of(configured).toAbsolutePath();
        try {
            ByteBuffer header;
            try (var input = Files.newInputStream(wav)) {
                header = ByteBuffer.wrap(input.readNBytes(512)).order(ByteOrder.LITTLE_ENDIAN);
            }
            if (header.limit() < 12 || !tag(header, 0).equals("RIFF") || !tag(header, 8).equals("WAVE")) {
                throw new IOException("Missing RIFF WAVE header");
            }
            int bytesPerSecond = 0;
            for (int chunk = 12; chunk + 8 <= header.limit();) {
                int offset = chunk + 8;
                long length = Integer.toUnsignedLong(header.getInt(chunk + 4));
                String type = tag(header, chunk);
                if (type.equals("fmt ") && length >= 16 && offset + 16 <= header.limit()) {
                    bytesPerSecond = header.getInt(offset + 8);
                }
                if (type.equals("data") && bytesPerSecond > 0) {
                    long beforeRead = System.nanoTime();
                    long dataBytes = Files.size(wav) - offset;
                    long readTime = beforeRead + (System.nanoTime() - beforeRead) / 2;
                    if (dataBytes <= 0) throw new IOException("The mixer has not written any samples");
                    // The file cursor is quantized by the writer's 4 KiB buffer on Windows.
                    long cursor = (dataBytes + 2048) * 1_000_000_000L / bytesPerSecond;
                    return new Audio(wav.toString(), Math.max(0, cursor - (readTime - time)));
                }
                long next = offset + length + (length & 1);
                if (next >= header.limit()) break;
                chunk = (int) next;
            }
            throw new IOException("Missing PCM format or sample data");
        } catch (IOException e) {
            LOGGER.warn("Could not align OpenAL mixer audio from {}", wav, e);
            return new Audio(wav.toString(), -1);
        }
    }

    private static String tag(ByteBuffer header, int offset) {
        return new String(header.array(), offset, 4, StandardCharsets.US_ASCII);
    }

    private record Frame(String file, long elapsedNanos, String phase, double phaseSeconds, Integer presentIndex) {
    }

    private record Presentation(int index, long elapsedNanos, long presentCallNanos, String phase, double phaseSeconds, boolean loadingScreen,
                                boolean worldComposited, boolean bridgeDrawn, Integer bridgeAnimationColor, String dimension) {
    }

    private record Audio(String wav, long startNanos) {
    }

    private record Recording(String route, long durationNanos, List<Frame> frames, Audio audio, List<Presentation> presentations) {
    }
}

