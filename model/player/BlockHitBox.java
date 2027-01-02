package model.player;

import model.SideRules;
import model.ball.Ball;
import model.ball.BlockSurface;

/** 手部單獨使用曲面，頭部與一般接球框沿用各自判定。 */
public final class BlockHitBox extends HitBox {
    private final double direction;
    private BlockSurface surface;

    public BlockHitBox(Player owner) {
        super(owner);
        direction = SideRules.directionTowardOpponent(owner.redSide);
    }

    public BlockSurface surface() {
        // 每個 MB 只在幾何設定改變時重建。鏡像在接觸與繪圖時各套用一次。
        double angle = rotationDegrees * direction;
        if (surface == null || surface.width() != width || surface.height() != height
                || surface.rotationDegrees() != angle) {
            surface = Team.handSurface(width, height, angle);
        }
        return surface;
    }

    public BlockSurface.Contact contact(Ball ball, double stepX, double stepY) {
        return surface().contact(ball.x - getCenterX(), ball.y - getCenterY(),
                stepX, stepY, ball.radius, direction);
    }

    @Override
    public boolean intersectsBall(Ball ball) {
        return contact(ball, 0, 0) != null;
    }
}
