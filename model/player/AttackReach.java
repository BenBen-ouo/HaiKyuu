package model.player;

import model.GameConfig;
import model.ball.Ball;
import model.ball.NetHitBox;

/** 防守方 MB 選擇起跳動作前，檢查配球方在球過網前是否還有合法攻擊機會。 */
public final class AttackReach {
    // 起跳鍵放開後才能再按。WS 的助跑期間也可放開。
    static final int MIN_PRESS_AGAIN_FRAMES = 2;

    private AttackReach() {}

    public static boolean canAttackBeforeCrossing(Team team, Player lastHitter, Ball ball, NetHitBox net) {
        // 超過防守方這一跳的時間，已不可能與第一球攻擊競爭。
        for (int frame = 0; frame <= QuickAttacker.MAX_JUMP_FRAMES; frame++) {
            double bx = ball.x + ball.vx * frame;
            if (team.redSide ? bx >= GameConfig.NET_X : bx <= GameConfig.NET_X) break;
            double by = heightAt(ball.y, ball.vy, frame);
            if (by + ball.radius >= GameConfig.FLOOR_Y || net.intersectsCircle(bx, by, ball.radius)) break;
            if (canHit(team.quickAttacker, lastHitter, frame, bx, by, ball.radius)
                    || canHit(team.wingSpiker, lastHitter, frame, bx, by, ball.radius)
                    || canHit(team.backPlayer, lastHitter, frame, bx, by, ball.radius)) return true;
        }
        return false;
    }

    private static boolean canHit(Player p, Player lastHitter, int frame, double bx, double by, double radius) {
        if (p == lastHitter || p.diving) return false;
        if (p instanceof BackPlayer && BackPlayer.isInsideThreeMeterLine(
                p.jumping ? p.jumpStartCenterX : p.x + p.imageWidth / 2.0, p.redSide)) return false;

        if (p.jumping) {
            // 已起跳只沿當前軌跡判斷，不能把已錯過擊球點的角色當作還能重新起跳。
            return p.isAttackReady() && p.attackHitBox.enabled
                    && overlaps(p, p.x + p.vx * frame, heightAt(p.y, p.vy, frame), bx, by, radius);
        }
        if (!PlayerPhysics.isOnGround(p)) return false;
        if (p instanceof WingSpiker wing && p.getAction() == PlayerAction.RUN_APPROACH) {
            int age = frame - wing.remainingApproachFrames();
            return age >= 0 && overlaps(p, wing.approachTakeoffX(),
                    heightAt(p.y, GameConfig.WS_JUMP_VELOCITY_Y, age), bx, by, radius);
        }
        if (p.getAction() != PlayerAction.IDLE && p.getAction() != PlayerAction.RUN_LOOP) return false;

        double startX = p.x;
        double vx = 0;
        double vy = GameConfig.MB_JUMP_VELOCITY_Y;
        int earliestAge = MIN_PRESS_AGAIN_FRAMES;
        int latestAge = frame;
        if (p instanceof WingSpiker wing) {
            startX = wing.approachTakeoffX();
            vy = GameConfig.WS_JUMP_VELOCITY_Y;
            latestAge -= WingSpiker.approachDurationFrames();
            earliestAge = 0;
        } else if (p instanceof BackPlayer back) {
            vx = back.plannedJumpVelocityX();
            vy = GameConfig.BACK_JUMP_VELOCITY_Y;
        }
        if (latestAge < earliestAge) return false;
        // 先排除所有起跳時機都無法水平進框的球。
        double endX = startX + vx * latestAge;
        if (bx + radius < Math.min(startX, endX) + p.attackHitBox.offsetX
                || bx - radius > Math.max(startX, endX) + p.attackHitBox.offsetX + p.attackHitBox.width) return false;
        // 同一個球位置，依序測試立即起跳與延後起跳，不假設對手已按鍵。
        for (int age = latestAge; age >= earliestAge; age--) {
            if (overlaps(p, startX + vx * age, heightAt(p.y, vy, age), bx, by, radius)) return true;
        }
        return false;
    }

    private static double heightAt(double y, double vy, int frames) {
        return y + vy * frames + GameConfig.GRAVITY * frames * (frames + 1) / 2;
    }

    private static boolean overlaps(Player p, double x, double y, double bx, double by, double radius) {
        if (y + p.imageHeight > GameConfig.FLOOR_Y) return false;
        double boundedX = Math.max(p.minX, Math.min(x, p.maxX - p.imageWidth));
        return p.attackHitBox.overlapsAt(boundedX + p.attackHitBox.offsetX, y + p.attackHitBox.offsetY,
                bx, by, radius);
    }
}
