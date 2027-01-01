package model.ball;

import model.GameConfig;

/** 正式碰撞與 AI 估計共用的攔網反射。 */
public final class BlockReflection {
    private static final double MIN_NORMAL_LENGTH = .001;
    private static final double CENTER_NORMAL_Y = -.2;
    // 指尖擦球偏向沿切線滑出，離開圓端後回到手掌的鏡面反射。只調方向。
    private static final double TIP_NORMAL_SCALE = .06;
    private static final double TIP_BLEND_END = .5;
    private BlockReflection() {}

    public static BallTrajectory.Velocity reflectHand(double vx, double vy, BlockSurface.Contact contact) {
        double incidence = -(vx * contact.nx() + vy * contact.ny()) / Math.max(MIN_NORMAL_LENGTH, Math.hypot(vx, vy));
        double blend = Math.clamp(Math.min(contact.tipWeight(), incidence) / TIP_BLEND_END, 0, 1);
        double normalScale = 1 - blend * (1 - TIP_NORMAL_SCALE);
        return reflect(vx, vy, contact.nx(), contact.ny(), 0,
                GameConfig.BLOCK_HITBOX_BOUNCE, GameConfig.BLOCK_HITBOX_MIN_REBOUND_SPEED, normalScale);
    }

    public static BallTrajectory.Velocity reflect(double vx, double vy, double nx, double ny,
            double fallbackDirectionX, double bounce, double minimumSpeed) {
        return reflect(vx, vy, nx, ny, fallbackDirectionX, bounce, minimumSpeed, 1);
    }

    private static BallTrajectory.Velocity reflect(double vx, double vy, double nx, double ny,
            double fallbackDirectionX, double bounce, double minimumSpeed, double normalScale) {
        double length = Math.hypot(nx, ny);
        if (length < MIN_NORMAL_LENGTH) {
            nx = vx == 0 ? fallbackDirectionX : Math.signum(vx);
            ny = CENTER_NORMAL_Y;
            length = Math.hypot(nx, ny);
        }
        nx /= length;
        ny /= length;
        double dot = vx * nx + vy * ny;
        double speed = Math.hypot(vx, vy) * bounce;
        double reflectedX = dot < 0 ? (vx - (1 + normalScale) * dot * nx) * bounce : nx * speed;
        double reflectedY = dot < 0 ? (vy - (1 + normalScale) * dot * ny) * bounce : ny * speed;
        double reflectedSpeed = Math.hypot(reflectedX, reflectedY);
        if (normalScale == 1 && reflectedSpeed >= minimumSpeed) return new BallTrajectory.Velocity(reflectedX, reflectedY);
        // 完全靜止的球沒有既有反射方向，沿本次碰撞法線推出。
        if (reflectedSpeed == 0) return new BallTrajectory.Velocity(nx * minimumSpeed, ny * minimumSpeed);
        double scale = Math.max(speed, minimumSpeed) / reflectedSpeed;
        return new BallTrajectory.Velocity(reflectedX * scale, reflectedY * scale);
    }
}
