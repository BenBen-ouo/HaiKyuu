/*
圖片資源載入器，優先從 JAR 內的 assets/images 讀取；開發執行時可回退到外部 assets。
已載入過的圖片會快取，避免每幀重複讀取檔案。
*/
package view;

import java.awt.AlphaComposite;
import java.awt.Image;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import model.GameConfig;
import network.TimingDiagnostics;

public class AssetLoader {
    private record GameImage(Image original, Image sprite) {}
    private static volatile Map<String, GameImage> gameImages = Collections.emptyMap();
    private final Map<String, Image> cache = new HashMap<>();

    /** GUI 啟動時一次解碼兩隊動作圖。只發布已完成的快取，額外檔名仍由各 renderer 自行管理。 */
    public static synchronized void preloadGameImages() {
        if (!gameImages.isEmpty()) return;
        AssetLoader loader = new AssetLoader();
        Map<String, GameImage> images = new HashMap<>();
        images.put("mikasa.png", new GameImage(loader.get("mikasa.png"), null));
        for (String action : new String[]{"back", "MB", "S", "WS", "MB ready attack",
                "attack1", "attack2", "attack3", "block1", "block2", "active-block", "dive1", "dive2", "dive3",
                "receive", "run1", "run2", "run3", "setting1", "setting2"}) {
            for (int team = 1; team <= 2; team++) {
                String name = "player " + team + " " + action + ".png";
                Image original = loader.get(name);
                images.put(name, new GameImage(original, original == null ? null : scaledPlayer(original)));
            }
        }
        // 缺圖仍沿用既有的替代繪製，避免每幀重試讀檔。
        gameImages = Collections.unmodifiableMap(images);
    }

    private static Image scaledPlayer(Image original) {
        BufferedImage sprite = new BufferedImage(GameConfig.PLAYER_IMAGE_WIDTH,
                GameConfig.PLAYER_IMAGE_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = sprite.createGraphics();
        try {
            g.setComposite(AlphaComposite.Src);
            g.drawImage(original, 0, 0, sprite.getWidth(), sprite.getHeight(), null);
        } finally {
            g.dispose();
        }
        return sprite;
    }

    Image playerSprite(String name) {
        GameImage ready = gameImages.get(name);
        return ready != null && ready.sprite() != null ? ready.sprite() : get(name);
    }

    public Image get(String fileName) {
        GameImage ready = gameImages.get(fileName);
        if (ready != null) return ready.original();
        if (cache.containsKey(fileName)) {
            return cache.get(fileName);
        }

        long loadStarted = TimingDiagnostics.beginDetail();
        BufferedImage image = null;

        try {
            try (InputStream resource = AssetLoader.class.getResourceAsStream("/assets/images/" + fileName)) {
                if (resource != null) {
                    image = ImageIO.read(resource);
                }
            }
            if (image == null) {
                try (InputStream resource = AssetLoader.class.getResourceAsStream("/assets/" + fileName)) {
                    if (resource != null) {
                        image = ImageIO.read(resource);
                    }
                }
            }
            if (image == null) {
                File imageFolderFile = new File("assets/images", fileName);
                File assetRootFile = new File("assets", fileName);
                if (imageFolderFile.exists()) {
                    image = ImageIO.read(imageFolderFile);
                } else if (assetRootFile.exists()) {
                    image = ImageIO.read(assetRootFile);
                }
            }

            // 強制轉成帶 alpha 的 ARGB 格式，確保透明通道被保留和一致
            if (image != null && image.getType() != BufferedImage.TYPE_INT_ARGB) {
                BufferedImage converted = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
                Graphics2D g2 = converted.createGraphics();
                g2.drawImage(image, 0, 0, null);
                g2.dispose();
                image = converted;
            }
        } catch (IOException e) {
            image = null;
        }

        cache.put(fileName, image);
        TimingDiagnostics.endAsset(fileName, loadStarted);
        return image;
    }
}
