package view;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Random;
import java.util.function.IntConsumer;
import model.GameConfig;
import model.GameModel;

/** 手動離屏比較。pixels 模式只輸出可跨版本逐幀比對的完整 ARGB 摘要。 */
public final class RenderBenchmark {
    private static final int WARMUP = 80;
    private static final int SAMPLES = 240;
    private static final int WIDTH = GameConfig.SCREEN_WIDTH;
    private static final int HEIGHT = GameConfig.SCREEN_HEIGHT;
    private static volatile RenderFrame captured;
    private final BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
    private final Graphics2D g = image.createGraphics();
    private final GameRenderer renderer = new GameRenderer();
    private final NetworkStatusRenderer overlay = new NetworkStatusRenderer();

    public static void main(String[] args) throws Exception {
        var benchmark = new RenderBenchmark();
        try {
            benchmark.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            long start = System.nanoTime();
            benchmark.renderer.prepareForFirstFrame();
            if (args.length == 1 && args[0].equals("pixels")) {
                benchmark.pixels();
            } else {
                System.out.printf(Locale.ROOT, "prepare %.3f ms%n", (System.nanoTime() - start) / 1e6);
                benchmark.measureScenes();
            }
        } finally {
            benchmark.g.dispose();
            DebugSettings.setHitBoxesVisible(false);
        }
    }

    private void measureScenes() {
        var model = new GameModel();
        var normal = RenderFrame.capture(model, null);
        draw(normal);
        model.redTeam.wingSpiker.assetName = "player 1 attack3.png";
        long start = System.nanoTime();
        draw(RenderFrame.capture(model, null));
        System.out.printf(Locale.ROOT, "first attack %.3f ms%n", (System.nanoTime() - start) / 1e6);
        measure("normal", i -> draw(normal));
        var connected = new RenderFrame(normal.players(), normal.ball(), normal.trail(), normal.smoke(),
                normal.match(), normal.net(), normal.netFlashFrames(), true,
                new RenderFrame.Connection("已連線", null, true));
        measure("blueConnected", i -> draw(connected));
        DebugSettings.setHitBoxesVisible(true);
        measure("debug", i -> draw(normal));
        DebugSettings.setHitBoxesVisible(false);
        var trail = scene(0, true, false, false);
        measure("trail", i -> draw(trail));
        var smoke = new RenderFrame[50];
        var landing = new RenderFrame[50];
        for (int i = 0; i < smoke.length; i++) {
            smoke[i] = scene(i, false, true, false);
            landing[i] = scene(i, true, true, true);
        }
        measure("capture", i -> captured = RenderFrame.capture(model, null));
        model.spikeEffect.spawnSmoke(300, GameConfig.FLOOR_Y);
        measure("captureSmoke", i -> captured = RenderFrame.capture(model, null));
        var effects = new SpikeEffectRenderer();
        measure("smokeOnly", i -> effects.draw(g, smoke[i % smoke.length]));
        measure("smokeFrame", i -> draw(smoke[i % smoke.length]));
        measure("blueLanding", i -> draw(landing[i % landing.length]));
    }

    private void draw(RenderFrame frame) {
        renderer.render(g, frame);
        overlay.draw(g, frame.connection());
    }

    private static RenderFrame scene(int age, boolean trail, boolean smoke, boolean blue) {
        var model = new GameModel();
        model.ball.rotationDegrees = age * 13.25;
        model.redTeam.wingSpiker.mirrorImage = age % 2 == 0;
        if (trail) {
            for (int i = 0; i < 9; i++) {
                model.spikeEffect.startSpikeTrail(i < 4);
                model.spikeEffect.addTrailPoint(200 + 14.7 * i, 510 + 12.2 * i);
                model.spikeEffect.update();
            }
        }
        if (smoke) {
            model.spikeEffect.spawnSmoke(300.75, GameConfig.FLOOR_Y);
            var p = model.spikeEffect.getSmokeParticles().get(0);
            var random = new Random(137 + age);
            for (int i = 0; i < p.blobCount; i++) {
                p.ox[i] = random.nextFloat(-12.5f, 12.5f);
                p.oy[i] = random.nextFloat(-6.25f, 6.25f);
                p.br[i] = random.nextFloat(.6f, 1.5f);
                p.ba[i] = random.nextFloat(.6f, 1.2f);
                p.rot[i] = random.nextFloat(-1.1f, 1.1f);
                for (int j = 0; j < p.shapeOffset[i].length; j++) {
                    p.shapeOffset[i][j] = random.nextFloat(.6f, 1.4f);
                }
            }
            p.currentRadius = p.startRadius + (p.maxRadius - p.startRadius) * age / p.maxFrames;
            p.remainingFrames -= age;
            p.y -= age * .55;
        }
        var f = RenderFrame.capture(model, null);
        if (!blue) return f;
        return new RenderFrame(f.players(), f.ball(), f.trail(), f.smoke(),
                new RenderFrame.Match(1, 0, false, null, "IN", 90, true), f.net(), 12, true,
                new RenderFrame.Connection("已連線", null, true));
    }

    private void pixels() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var bytes = ByteBuffer.allocate(WIDTH * HEIGHT * Integer.BYTES);
        var pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        double[] xs = {300.75, 0.25, WIDTH - .5, -20.5, WIDTH + 20.5, -200, WIDTH + 200};
        for (int i = 0; i < 120; i++) {
            DebugSettings.setHitBoxesVisible(i % 3 == 0);
            var f = scene(i % 50, i % 4 != 0, i % 10 != 9, i % 2 != 0);
            if (!f.smoke().isEmpty()) {
                var p = f.smoke().get(0);
                double y = i % 11 == 0 ? .75 : i % 5 == 0 ? HEIGHT - .25 : p.y();
                var moved = new RenderFrame.Smoke(xs[i % xs.length], y, p.currentRadius(),
                        p.remainingFrames(), p.maxFrames(), p.blobs());
                f = new RenderFrame(f.players(), f.ball(), f.trail(), java.util.List.of(moved),
                        f.match(), f.net(), f.netFlashFrames(), f.mirrorWorld(), f.connection());
            }
            draw(f);
            bytes.asIntBuffer().put(pixels);
            System.out.println(i + " " + HexFormat.of().formatHex(digest.digest(bytes.array())));
        }
    }

    private static void measure(String name, IntConsumer work) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var gc = ManagementFactory.getGarbageCollectorMXBeans();
        long[] times = new long[SAMPLES];
        for (int i = 0; i < WARMUP; i++) work.accept(i);
        long collections = gc.stream().mapToLong(b -> b.getCollectionCount()).sum();
        long bytes = bean.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < times.length; i++) {
            long start = System.nanoTime();
            work.accept(i);
            times[i] = System.nanoTime() - start;
        }
        bytes = bean.getCurrentThreadAllocatedBytes() - bytes;
        collections = gc.stream().mapToLong(b -> b.getCollectionCount()).sum() - collections;
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,
                "%s mean=%.3f p95=%.3f p99=%.3f max=%.3f late=%d bytes=%d gc=%d%n",
                name, Arrays.stream(times).average().orElseThrow() / 1e6, times[(int) Math.ceil(.95 * SAMPLES) - 1] / 1e6,
                times[(int) Math.ceil(.99 * SAMPLES) - 1] / 1e6, times[SAMPLES - 1] / 1e6,
                Arrays.stream(times).filter(n -> n > 1_000_000_000L / GameConfig.TICKS_PER_SECOND).count(),
                bytes / SAMPLES, collections);
    }
}
