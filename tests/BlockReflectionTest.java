package model.ball;

import model.GameConfig;

/** 最低速只等比補足反射向量；高速、頭框與鏡像不因下限改變。 */
public final class BlockReflectionTest {
    public static void main(String[] args) {
        testHandSurface();
        for (double direction : new double[]{-1, 1}) {
            for (double incoming : new double[]{0, .1, 2, 5, 20}) {
                var original = BlockReflection.reflect(-direction * incoming, incoming / 2,
                        direction, -.4, direction, GameConfig.BLOCK_HITBOX_BOUNCE, 0);
                var limited = BlockReflection.reflect(-direction * incoming, incoming / 2,
                        direction, -.4, direction, GameConfig.BLOCK_HITBOX_BOUNCE,
                        GameConfig.BLOCK_HITBOX_MIN_REBOUND_SPEED);
                double oldSpeed = Math.hypot(original.x(), original.y());
                double speed = Math.hypot(limited.x(), limited.y());
                check(Math.abs(speed - Math.max(oldSpeed, GameConfig.BLOCK_HITBOX_MIN_REBOUND_SPEED)) < 1e-9,
                        "只補足低於下限的總速度");
                if (oldSpeed > 0) {
                    check(Math.abs(original.x() * limited.y() - original.y() * limited.x()) < 1e-9
                            && original.x() * limited.x() + original.y() * limited.y() > 0,
                            "慢球反射方向不變");
                } else check(limited.x() * direction > 0 && limited.y() < 0, "靜止球沿法線彈開");
                var mirror = BlockReflection.reflect(direction * incoming, incoming / 2,
                        -direction, -.4, -direction, GameConfig.BLOCK_HITBOX_BOUNCE,
                        GameConfig.BLOCK_HITBOX_MIN_REBOUND_SPEED);
                check(Math.abs(limited.x() + mirror.x()) < 1e-9 && Math.abs(limited.y() - mirror.y()) < 1e-9,
                        "左右反射完全鏡像");
            }
        }
        var head = BlockReflection.reflect(-.1, 0, 1, 0, 1, GameConfig.BLOCK_HEAD_BOUNCE, 0);
        check(Math.abs(Math.hypot(head.x(), head.y()) - .1 * GameConfig.BLOCK_HEAD_BOUNCE) < 1e-9,
                "頭框不套用手部速度下限");
        var center = BlockReflection.reflect(0, 0, 0, 0, -1, GameConfig.BLOCK_HITBOX_BOUNCE,
                GameConfig.BLOCK_HITBOX_MIN_REBOUND_SPEED);
        check(Double.isFinite(center.x()) && center.x() <= 0 && Double.isFinite(center.y()),
                "靜止同心碰撞仍有有限且正確朝向的結果");
        System.out.println("BlockReflectionTest passed");
    }
    private static void testHandSurface() {
        var flat = new BlockSurface(8, 48, 0, 0, 0, .3);
        var convex = new BlockSurface(8, 48, 0, 3, 0, .3);
        var concave = new BlockSurface(8, 48, 0, -3, 0, .3);
        check(convex.contact(18, 0, 0, 0, 12, 1) != null
                && flat.contact(18, 0, 0, 0, 12, 1) == null
                && concave.contact(15, 0, 0, 0, 12, 1) == null, "弧度必須改變實際觸球邊界");
        for (var hand : new BlockSurface[]{flat, convex, concave}) {
            var upper = hand.contact(-50, -12, -100, 0, 12, 1);
            var lower = hand.contact(-50, 12, -100, 0, 12, 1);
            check(upper != null && lower != null && upper.nx() > 0 && lower.nx() > 0,
                    "高速貫穿時取最先碰到的迎球面");
            check(hand.contact(upper.x(), upper.y(), 0, 0, 12, 1) == null, "分離後球不得留在手框內");
            int sign = hand == convex ? 1 : hand == concave ? -1 : 0;
            check(Math.signum(upper.ny()) == -sign && Math.signum(lower.ny()) == sign,
                    "內凹、直掌及外凸的上下段法線方向");
            for (int y = -20; y <= 20; y++) {
                var inside = hand.contact(0, y, 0, 0, 12, 1);
                check(inside != null && hand.contact(inside.x(), inside.y(), 0, 0, 12, 1) == null,
                        "首次伸手深度重疊時，分離後也要離開相鄰曲面");
            }
        }
        check(flat.contact(-50, -36, -100, 0, 12, 1) != null
                && flat.contact(-50, -36.01, -100, 0, 12, 1) == null, "指尖相切與擦邊未碰到");
        var tip = new BlockSurface(8, 48, 30, 2, 1.5, .3);
        var hit = tip.contact(-20, -32, -50, 0, 12, 1);
        var mirror = tip.contact(20, -32, 50, 0, 12, -1);
        check(hit != null && mirror != null && hit.tipWeight() > 0 && hit.x() == -mirror.x()
                && hit.y() == mirror.y() && hit.nx() == -mirror.nx() && hit.ny() == mirror.ny(), "曲面指尖鏡像");
        for (double speed : new double[]{0, 1, 18}) {
            var v = BlockReflection.reflectHand(-speed, 0, hit);
            check(Math.abs(Math.hypot(v.x(), v.y()) - Math.max(GameConfig.BLOCK_HITBOX_MIN_REBOUND_SPEED,
                    speed * GameConfig.BLOCK_HITBOX_BOUNCE)) < 1e-9, "擦手偏轉不改總速度");
            check(v.x() * hit.nx() + v.y() * hit.ny() >= 0, "擦球朝手框外反彈");
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
