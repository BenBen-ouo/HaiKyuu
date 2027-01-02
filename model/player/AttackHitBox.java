/*
攻擊動作專用碰撞箱，使用相對於角色圖片左上角的位置與大小。
只有角色進入攻擊準備或揮臂狀態時啟用，負責扣球命中判定。
*/
package model.player;

import model.ball.Ball;

public class AttackHitBox {
    private final Player owner;

    public boolean enabled = false;
    public double offsetX = 0;
    public double offsetY = 0;
    public double width = 0;
    public double height = 0;

    public AttackHitBox(Player owner) {
        this.owner = owner;
    }

    public void set(double offsetX, double offsetY, double width, double height) {
        if (!Double.isFinite(offsetX) || !Double.isFinite(offsetY)
                || !Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid attack hitbox geometry");
        }
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.width = width;
        this.height = height;
    }

    public void enable() {
        enabled = true;
    }

    public void disable() {
        enabled = false;
    }

    public double getX() {
        return owner.x + offsetX;
    }

    public double getY() {
        return owner.y + offsetY;
    }

    public double getCenterX() {
        return getX() + width / 2.0;
    }

    public double getCenterY() {
        return getY() + height / 2.0;
    }

    public boolean intersectsBall(Ball ball) {
        if (!enabled || width <= 0 || height <= 0) {
            return false;
        }

        return overlapsAt(getX(), getY(), ball.x, ball.y, ball.radius);
    }

    /** 起跳預測只檢查指定位置的幾何重疊，不啟用碰撞框。 */
    boolean overlapsAt(double left, double top, double ballX, double ballY, double radius) {
        double dx = ballX - Math.max(left, Math.min(ballX, left + width));
        double dy = ballY - Math.max(top, Math.min(ballY, top + height));
        return dx * dx + dy * dy <= radius * radius;
    }
}
