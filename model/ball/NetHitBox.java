/*
網子專用碰撞箱，保存網子碰撞區域的位置與大小。
預設值由 GameConfig 讀取，可透過 set 方法或 GameConfig 的 NET_HITBOX 設定調整。
只負責判定球是否碰到網子的左右側或上方，反彈處理由 Ball 處理。
*/
package model.ball;

import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import model.GameConfig;

public final class NetHitBox {
    private double centerX;
    private double topY;
    private double width;
    private double height;

    public NetHitBox() {
        resetToConfig();
    }

    public void resetToConfig() {
        set(
                GameConfig.NET_HITBOX_CENTER_X,
                GameConfig.NET_HITBOX_TOP_Y,
                GameConfig.NET_HITBOX_WIDTH,
                GameConfig.NET_HITBOX_HEIGHT
        );
    }

    public void set(double centerX, double topY, double width, double height) {
        if (!Double.isFinite(centerX) || !Double.isFinite(topY)
                || !Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid net hitbox geometry");
        }
        this.centerX = centerX;
        this.topY = topY;
        this.width = width;
        this.height = height;
    }

    public double getLeft() {
        return centerX - width / 2.0;
    }

    public double getRight() {
        return centerX + width / 2.0;
    }

    public double getTop() {
        return topY;
    }

    public double getBottom() {
        return topY + height;
    }

    public double getTopRadius() {
        return Math.min(width / 2.0, height);
    }

    public double getCenterX() {
        return centerX;
    }

    /** 頂端半圓、底端直角的實際網子形狀。 */
    public Shape getShape() {
        double radius = getTopRadius();
        Area shape = new Area(new Rectangle2D.Double(
                getLeft(), topY + radius, width, height - radius));
        shape.add(new Area(new Ellipse2D.Double(
                centerX - radius, topY, radius * 2, radius * 2)));
        return shape;
    }

    public boolean intersectsBall(Ball ball) {
        return intersectsCircle(ball.x, ball.y, ball.radius);
    }

    /** 自由飛行預測與實際碰網共用網頂半圓及網身。 */
    public boolean intersectsCircle(double x, double y, double ballRadius) {
        // 網子底部預設與地板重合，不需要處理球從下方撞網的情況。
        if (y > getBottom()) {
            return false;
        }

        double radius = getTopRadius();
        if (y < topY + radius) {
            double dx = x - centerX;
            double dy = y - (topY + radius);
            double contactDistance = ballRadius + radius;
            return dx * dx + dy * dy <= contactDistance * contactDistance;
        }

        double nearestX = Math.max(getLeft(), Math.min(x, getRight()));
        double nearestY = Math.max(topY + radius, Math.min(y, getBottom()));
        double dx = x - nearestX;
        double dy = y - nearestY;

        return dx * dx + dy * dy <= ballRadius * ballRadius;
    }
}
