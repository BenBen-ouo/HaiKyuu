package view;

import controller.GameController;
import controller.KeyboardController;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;
import javax.swing.SwingUtilities;
import model.GameConfig;
import model.GameModel;

/** 在新 JVM 執行，量測首次判決並驗證預熱不改畫面、模型或特效。 */
public final class RenderWarmupTest {
    public static void main(String[] args) throws Exception {
        var model = new GameModel();
        var before = RenderFrame.capture(model, null);
        long started = System.nanoTime();
        SwingUtilities.invokeAndWait(() -> new GamePanel(model,
                new GameController(model, new KeyboardController())));
        System.out.printf("render preparation %.3f ms%n", elapsed(started));
        check(before.equals(RenderFrame.capture(model, null)), "面板預熱不得觸球、給分或產生模型特效");

        var image = image();
        var g = image.createGraphics();
        try {
            hints(g);
            var display = new MatchDisplay();
            for (String text : new String[]{"IN", "OUT", "TOUCH OUT", "發球犯規", "後排三米線", "四觸違規"}) {
                started = System.nanoTime();
                display.draw(g, new RenderFrame.Match(1, 0, false, null, text, 90, true), false);
                // 時間只供比較，不把 OS 排程或機器效能寫成脆弱的測試門檻。
                System.out.printf("prepared judgment %s %.3f ms%n", text, elapsed(started));
            }
        } finally { g.dispose(); }

        var prepared = new GameRenderer();
        prepared.prepareForFirstFrame();
        prepared.prepareForFirstFrame();
        var raw = new GameRenderer();
        for (boolean mirror : new boolean[]{false, true}) {
            check(Arrays.equals(pixels(render(raw, model, mirror)), pixels(render(prepared, model, mirror))),
                    "離屏樣本不得殘留在正式畫面");
            model.transientMessage = "IN"; model.transientMessageTimer = 90; model.transientMessageIsRed = true;
            model.spikeEffect.spawnSmoke(580, GameConfig.FLOOR_Y);
            var snapshot = RenderFrame.capture(model, null);
            check(Arrays.equals(pixels(render(raw, model, mirror)), pixels(render(prepared, model, mirror))),
                    "預熱後判決、煙霧與鏡像維持原有像素");
            check(snapshot.equals(RenderFrame.capture(model, null)), "繪圖不得推進或修改模型");
            model.spikeEffect.clear(); model.transientMessageTimer = 0;
        }
        checkSmokeRegions();
        checkDebugNet(prepared, model);
        System.out.println("RenderWarmupTest passed");
    }

    private static void checkSmokeRegions() {
        var renderer = new SpikeEffectRenderer();
        var reference = new SpikeEffectRenderer();
        var shape = List.of(1.4f, .6f, 1.3f, 1.1f, .9f, 1.2f);
        var blob = new RenderFrame.SmokeBlob(-12.5f, 6.25f, 1.5f, 1.2f, 1.08f, shape);
        // 兩個全透明角落粒子讓參考畫面涵蓋整幅畫布，避免把局部裁切結果當作預期值。
        var invisible = new RenderFrame.SmokeBlob(0, 0, 1, 0, 0, shape);
        var start = new RenderFrame.Smoke(0, 0, 10, 1, 1, List.of(invisible));
        var end = new RenderFrame.Smoke(GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT,
                10, 1, 1, List.of(invisible));
        for (double x : new double[]{310.75, 325.5, -3, GameConfig.SCREEN_WIDTH + 12, -220, 310.75}) {
            for (double y : new double[]{GameConfig.FLOOR_Y, .5, GameConfig.SCREEN_HEIGHT - .25}) {
                var smoke = new RenderFrame.Smoke(x, y, 55, 32, 50, List.of(blob));
                var expected = smokePixels(reference, List.of(start, smoke, end));
                var actual = smokePixels(renderer, List.of(smoke));
                check(Arrays.equals(expected, actual), "煙霧裁切或重用造成像素差異 " + x + ", " + y);
                if (x == 310.75) check(Arrays.stream(actual).anyMatch(p -> p != 0), "可見煙霧不可遺失");
                if (x == -220) check(Arrays.stream(actual).allMatch(p -> p == 0), "畫面外煙霧不可殘留");
            }
        }
    }

    private static int[] smokePixels(SpikeEffectRenderer renderer, List<RenderFrame.Smoke> smoke) {
        var f = RenderFrame.capture(new GameModel(), null);
        var frame = new RenderFrame(f.players(), f.ball(), f.trail(), smoke,
                f.match(), f.net(), 0, false, null);
        var result = image();
        var g = result.createGraphics();
        try {
            hints(g);
            renderer.draw(g, frame);
        } finally { g.dispose(); }
        return pixels(result);
    }

    private static void checkDebugNet(GameRenderer renderer, GameModel model) {
        DebugSettings.setHitBoxesVisible(true);
        try {
            var before = pixels(render(renderer, model, true));
            model.netHitBox.set(400, 370, 16, 200);
            var changed = pixels(render(renderer, model, true));
            check(!Arrays.equals(before, changed), "除錯網框必須跟著快照改變");
            check(Arrays.equals(changed, pixels(render(new GameRenderer(), model, true))),
                    "舊網框不得影響新幾何");
        } finally {
            DebugSettings.setHitBoxesVisible(false);
        }
    }
    private static double elapsed(long started) { return (System.nanoTime() - started) / 1e6; }
    private static BufferedImage image() {
        return new BufferedImage(GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT, BufferedImage.TYPE_INT_ARGB);
    }
    private static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }
    private static BufferedImage render(GameRenderer renderer, GameModel model, boolean mirror) {
        var result = image(); var g = result.createGraphics();
        try { hints(g); renderer.render(g, model, mirror); } finally { g.dispose(); }
        return result;
    }
    private static int[] pixels(BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
