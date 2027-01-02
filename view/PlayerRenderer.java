package view;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import model.GameConfig;
import model.SideRules;

/** 只繪製已擷取的角色圖片及權威碰撞框，不讀取可變角色。 */
public final class PlayerRenderer {
    private static final Color RED_HITBOX_FILL = new Color(255, 40, 40, 70);
    private static final Color BLUE_HITBOX_FILL = new Color(0, 90, 255, 70);
    private static final Color RED_HITBOX_STROKE = new Color(220, 0, 0);
    private static final Color BLUE_HITBOX_STROKE = new Color(0, 60, 220);
    private static final Color ATTACK_HITBOX_FILL = new Color(255, 190, 0, 80);
    private static final Color ATTACK_HITBOX_STROKE = new Color(255, 140, 0);
    private static final AlphaComposite REGULAR_FILL = AlphaComposite.SrcOver.derive(.45f);
    private static final AlphaComposite BLOCK_FILL = AlphaComposite.SrcOver.derive(.55f);
    private static final BasicStroke HITBOX_STROKE = new BasicStroke(2);
    private static final int FALLBACK_BODY_ARC = 14;
    private static final Font BLOCK_TOUCH_FONT = new Font("Arial", Font.BOLD, 16);
    private static final String BLOCK_TOUCH_TEXT = "\\ touch ! /";
    private static final int BLOCK_TOUCH_GAP_PX = 8;

    private final AssetLoader assets;

    public PlayerRenderer(AssetLoader assets) {
        this.assets = assets;
    }

    public void draw(Graphics2D g, RenderFrame.PlayerImage player) {
        int x = (int) Math.round(player.x());
        int y = (int) Math.round(player.y());
        Image image = player.width() == GameConfig.PLAYER_IMAGE_WIDTH
                && player.height() == GameConfig.PLAYER_IMAGE_HEIGHT && canUseSprite(g)
                ? assets.playerSprite(player.assetName()) : assets.get(player.assetName());
        if (image != null) {
            g.drawImage(image, player.mirrorImage() ? x + player.width() : x, y,
                    player.mirrorImage() ? -player.width() : player.width(), player.height(), null);
        } else {
            g.setColor(player.redSide() ? new Color(220, 90, 90) : new Color(80, 125, 220));
            g.fillRoundRect(x, y, player.width(), player.height(), FALLBACK_BODY_ARC, FALLBACK_BODY_ARC);
        }
        if (!DebugSettings.areHitBoxesVisible()) return;
        Color fill = player.redSide() ? RED_HITBOX_FILL : BLUE_HITBOX_FILL;
        Color stroke = player.redSide() ? RED_HITBOX_STROKE : BLUE_HITBOX_STROKE;
        drawBox(g, player.regular(), fill, stroke, REGULAR_FILL, false);
        if (player.block() != null) drawHand(g, player.block(), player.redSide(), fill);
        drawBox(g, player.head(), fill, Color.BLACK, BLOCK_FILL, true);
        drawBox(g, player.attack(), ATTACK_HITBOX_FILL, ATTACK_HITBOX_STROKE, REGULAR_FILL, false);
    }

    /** 只在整數平移與水平鏡像下使用預縮圖，避免 HiDPI 或插值造成二次取樣。 */
    private static boolean canUseSprite(Graphics2D g) {
        var t = g.getTransform();
        return Math.abs(t.getScaleX()) == 1 && t.getScaleY() == 1
                && t.getShearX() == 0 && t.getShearY() == 0
                && t.getTranslateX() == Math.rint(t.getTranslateX())
                && t.getTranslateY() == Math.rint(t.getTranslateY())
                && g.getRenderingHint(RenderingHints.KEY_INTERPOLATION) == null
                && g.getRenderingHint(RenderingHints.KEY_RENDERING) != RenderingHints.VALUE_RENDER_QUALITY;
    }

    private void drawHand(Graphics2D g, RenderFrame.Hand hand, boolean redSide, Color fill) {
        var spine = hand.surface().spine();
        var path = new Path2D.Double();
        path.moveTo(spine.getFirst().x(), spine.getFirst().y());
        for (int i = 1; i < spine.size(); i++) path.lineTo(spine.get(i).x(), spine.get(i).y());
        var outline = new BasicStroke((float) hand.surface().width(), BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND).createStrokedShape(path);
        Graphics2D layer = (Graphics2D) g.create();
        try {
            layer.translate(hand.centerX(), hand.centerY());
            layer.scale(SideRules.directionTowardOpponent(redSide), 1);
            layer.setComposite(BLOCK_FILL);
            layer.setColor(fill);
            layer.fill(outline);
            layer.setComposite(AlphaComposite.SrcOver);
            layer.setColor(Color.BLACK);
            layer.setStroke(HITBOX_STROKE);
            layer.draw(outline);
        } finally {
            layer.dispose();
        }
    }

    private void drawBox(Graphics2D g, RenderFrame.Box box, Color fill, Color stroke,
            AlphaComposite composite, boolean ellipse) {
        if (box == null) return;
        Graphics2D layer = (Graphics2D) g.create();
        try {
            layer.rotate(Math.toRadians(box.rotationDegrees()),
                    box.x() + box.width() / 2, box.y() + box.height() / 2);
            int x = (int) Math.round(box.x());
            int y = (int) Math.round(box.y());
            int width = (int) Math.round(box.width());
            int height = (int) Math.round(box.height());
            layer.setColor(fill);
            layer.setComposite(composite);
            if (ellipse) layer.fillOval(x, y, width, height);
            else layer.fillRoundRect(x, y, width, height, box.arcWidth(), box.arcHeight());
            layer.setComposite(AlphaComposite.SrcOver);
            layer.setColor(stroke);
            layer.setStroke(HITBOX_STROKE);
            if (ellipse) layer.drawOval(x, y, width, height);
            else layer.drawRoundRect(x, y, width, height, box.arcWidth(), box.arcHeight());
        } finally {
            layer.dispose();
        }
    }

    /** 在世界鏡像完成後繪字，避免藍方 Client 看到反轉文字。 */
    public void drawBlockTouch(Graphics2D g, RenderFrame.PlayerImage player, boolean mirrorWorld) {
        if (!player.showBlockTouch()) return;
        Graphics2D text = (Graphics2D) g.create();
        try {
            text.setFont(BLOCK_TOUCH_FONT);
            text.setColor(player.redSide() ? RED_HITBOX_STROKE : BLUE_HITBOX_STROKE);
            double x = mirrorWorld ? GameConfig.SCREEN_WIDTH - player.x() - player.width() : player.x();
            int textX = (int) Math.round(x + player.width() / 2.0
                    - text.getFontMetrics().stringWidth(BLOCK_TOUCH_TEXT) / 2.0);
            text.drawString(BLOCK_TOUCH_TEXT, textX, (int) Math.round(player.y()) - BLOCK_TOUCH_GAP_PX);
        } finally {
            text.dispose();
        }
    }
}
