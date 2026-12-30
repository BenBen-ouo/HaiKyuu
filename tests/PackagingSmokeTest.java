import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;
import model.GameConfig;
import model.GameModel;
import view.AssetLoader;
import view.GameRenderer;
import view.LauncherPanel;
import view.PlayerRenderer;
import view.RenderFrame;

/** 從沒有外部 assets 的工作目錄執行，確認 JAR 內全部圖片可讀且畫面可繪。 */
public final class PackagingSmokeTest {
    public static void main(String[] imageNames) {
        if (imageNames.length == 0) {
            throw new AssertionError("沒有提供需要驗證的圖片清單");
        }

        AssetLoader.preloadGameImages();
        AssetLoader assets = new AssetLoader();
        AssetLoader second = new AssetLoader();
        PlayerRenderer players = new PlayerRenderer(assets);
        for (String imageName : imageNames) {
            if (AssetLoader.class.getResource("/assets/images/" + imageName) == null) {
                throw new AssertionError("JAR 缺少圖片資源：" + imageName);
            }
            Image image = assets.get(imageName);
            if (image == null || image.getWidth(null) <= 0 || image.getHeight(null) <= 0) {
                throw new AssertionError("無法解碼圖片：" + imageName);
            }
            if (imageName.startsWith("player ") || imageName.equals("mikasa.png")) {
                if (image != second.get(imageName)) throw new AssertionError("未預載圖片：" + imageName);
            }
            if (imageName.startsWith("player ")) checkPlayerPixels(players, imageName, image);
        }

        BufferedImage frame = new BufferedImage(
                GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = frame.createGraphics();
        try {
            new GameRenderer().render(graphics, new GameModel());
        } finally {
            graphics.dispose();
        }
        if (frame.getRGB(GameConfig.SCREEN_WIDTH / 2, 0) == 0) {
            throw new AssertionError("球場畫面沒有繪製");
        }

        LauncherPanel launcher = new LauncherPanel("127.0.0.1", new LauncherPanel.Actions() {
            @Override public void startLocal() {}
            @Override public void startAiMatch(boolean playerRedSide, model.ai.AiDifficulty difficulty) {}
            @Override public String startHost() { return null; }
            @Override public String join(String ip) { return null; }
        });
        if (launcher.getComponentCount() == 0) {
            throw new AssertionError("Launcher 沒有建立畫面元件");
        }
        System.out.println("PackagingSmokeTest passed: " + imageNames.length + " images");
    }

    private static void checkPlayerPixels(PlayerRenderer renderer, String name, Image original) {
        int w = GameConfig.PLAYER_IMAGE_WIDTH;
        int h = GameConfig.PLAYER_IMAGE_HEIGHT;
        var expected = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var actual = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (boolean mirror : new boolean[]{false, true}) {
            for (boolean flip : new boolean[]{false, true}) {
                var reference = expected.createGraphics();
                var g = actual.createGraphics();
                try {
                    for (var layer : new Graphics2D[]{reference, g}) {
                        layer.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        layer.fillRect(0, 0, w, h);
                        if (mirror) {
                            layer.translate(w, 0);
                            layer.scale(-1, 1);
                        }
                    }
                    reference.drawImage(original, flip ? w : 0, 0, flip ? -w : w, h, null);
                    renderer.draw(g, new RenderFrame.PlayerImage(0, 0, w, h, name, flip, true,
                            null, null, null, null, false));
                    if (!Arrays.equals(((DataBufferInt) expected.getRaster().getDataBuffer()).getData(),
                            ((DataBufferInt) actual.getRaster().getDataBuffer()).getData())) {
                        throw new AssertionError("角色圖片像素不同 " + name + " mirror=" + mirror + " flip=" + flip);
                    }
                } finally {
                    reference.dispose();
                    g.dispose();
                }
            }
        }
    }
}
