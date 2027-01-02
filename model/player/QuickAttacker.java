/*
快攻手 MB 的角色邏輯；正常來回的貼網第一球可起跳攻擊，其餘依本隊第一球狀態決定動作。
*/
package model.player;

import model.GameConfig;
import model.TeamInput;
import model.ball.Ball;
import model.ball.NetHitBox;

public final class QuickAttacker extends Player {
    static final int MAX_JUMP_FRAMES = (int) Math.ceil(-2 * GameConfig.MB_JUMP_VELOCITY_Y / GameConfig.GRAVITY);

    public record FirstBallWindow(int firstFrame, int lastFrame) {
        public static final FirstBallWindow NONE = new FirstBallWindow(-1, -1);

        public boolean reachable() { return firstFrame >= 0; }
    }

    private final NetHitBox netHitBox;
    private boolean previousMbActionPressed = false;
    private int countedBlockJumps;
    private boolean opponentFirstTouchSeen;
    public final BlockHitBox blockHitBox;
    public final CircleHitBox headBlockHitBox;

    public QuickAttacker(String assetName, double x, double y, boolean redSide) {
        this(assetName, x, y, redSide, new NetHitBox());
    }

    QuickAttacker(String assetName, double x, double y, boolean redSide, NetHitBox netHitBox) {
        super(assetName, x, y, redSide);
        this.netHitBox = java.util.Objects.requireNonNull(netHitBox);
        blockHitBox = new BlockHitBox(this);
        headBlockHitBox = new CircleHitBox(this);
    }

    @Override
    public void resetToInitial() {
        super.resetToInitial();
        previousMbActionPressed = false;
        resetBlockJumpCount();
    }

    public void resetBlockJumpCount() {
        countedBlockJumps = 0;
        opponentFirstTouchSeen = false;
    }

    /** 對手在新球權接起第一顆一般球，攔網起跳從第一次重新計算。 */
    public void beginOpponentReceiveCycle() {
        countedBlockJumps = 0;
        opponentFirstTouchSeen = true;
    }

    public int getCountedBlockJumps() {
        return countedBlockJumps;
    }

    public boolean hasSeenOpponentFirstTouch() {
        return opponentFirstTouchSeen;
    }

    public void applyBlockJumpState(int count, boolean firstTouchSeen) {
        countedBlockJumps = Math.max(0, count);
        opponentFirstTouchSeen = firstTouchSeen;
    }

    @Override
    public void update(TeamInput input) {
        clearAttackAttempt();
        boolean justPressedQuick = input.mbActionPressed && !previousMbActionPressed;
        if (input.opponentHasFirstRegularTouch) opponentFirstTouchSeen = true;

        vx = 0;

        if (action == PlayerAction.ATTACK_READY || action == PlayerAction.ATTACK_SWING) {
            if (isHeldAttackReady(input.mbActionPressed, justPressedQuick)
                    && input.canResolveAttack && !input.attackLocked && input.lastHitter != this
                    && (input.hasFirstRegularTouch || input.canMbAttackFirstBall
                            && input.ball != null && isBallOnOwnSide(input.ball.x))
                    && isBallInAttackBox(input)) {
                queueAttackAttempt();
            }

            applyGravity();
            updateActionAnimation();
            previousMbActionPressed = input.mbActionPressed;
            return;
        }

        if (action == PlayerAction.BLOCK) {
            applyGravity();
            updateActionAnimation();
            previousMbActionPressed = input.mbActionPressed;
            return;
        }

        if (justPressedQuick) {
            if (input.hasFirstRegularTouch || input.canMbAttackFirstBall && firstBallAttackContactFrames(input.ball) >= 0) {
                startAttackReady(0);
                vy = GameConfig.MB_JUMP_VELOCITY_Y;
            } else {
                startBlockAnimation();
                vy = GameConfig.MB_JUMP_VELOCITY_Y
                        * (opponentFirstTouchSeen && countedBlockJumps > 0
                                ? GameConfig.MB_REPEAT_BLOCK_JUMP_SPEED_MULTIPLIER : 1.0);
                if (opponentFirstTouchSeen) countedBlockJumps++;
            }
        }

        applyGravity();
        updateActionAnimation();
        if (!jumping && action == PlayerAction.IDLE) {
            animation.show(teamAsset(input.hasFirstRegularTouch ? "MB ready attack" : "MB"));
        }
        previousMbActionPressed = input.mbActionPressed;
    }

    /** 從當前幀起跳至球心在本場且球進框的最早幀數，-1 表示不可達。 */
    public int firstBallAttackContactFrames(Ball ball) {
        return firstBallAttackWindow(ball).firstFrame();
    }

    /** 可在球過網前起跳。球與 MB 重力相同，相對直線運動只會產生一段連續交會。 */
    public FirstBallWindow firstBallAttackWindow(Ball ball) {
        if (ball == null || !PlayerPhysics.isOnGround(this) || action != PlayerAction.IDLE
                || !isBallOnOwnSide(ball.x) && (redSide ? ball.vx >= 0 : ball.vx <= 0)) {
            return FirstBallWindow.NONE;
        }
        double left = x + attackHitBox.offsetX;
        int first = -1;
        int last = -1;
        for (int frame = 1; frame <= MAX_JUMP_FRAMES; frame++) {
            double gravityTravel = GameConfig.GRAVITY * frame * (frame + 1) / 2;
            double bx = ball.x + ball.vx * frame;
            double by = ball.y + ball.vy * frame + gravityTravel;
            double py = y + GameConfig.MB_JUMP_VELOCITY_Y * frame + gravityTravel;
            if (py > GameConfig.FLOOR_Y - imageHeight || by + ball.radius >= GameConfig.FLOOR_Y
                    || netHitBox.intersectsCircle(bx, by, ball.radius)) break;
            if (frame < AttackReach.MIN_PRESS_AGAIN_FRAMES || !isBallOnOwnSide(bx)) continue;
            if (attackHitBox.overlapsAt(left, py + attackHitBox.offsetY, bx, by, ball.radius)) {
                if (first < 0) first = frame;
                last = frame;
            } else if (first >= 0) break;
        }
        return first < 0 ? FirstBallWindow.NONE : new FirstBallWindow(first, last);
    }

    private boolean isBallOnOwnSide(double ballX) {
        return redSide ? ballX < GameConfig.NET_X : ballX > GameConfig.NET_X;
    }

    public boolean isHeadBlockHitBoxActive() {
        return jumping && (getBlockPhase() == BlockPhase.RAISING || getBlockPhase() == BlockPhase.RETRACTING);
    }

    public HitBox activeBlockHitBox() {
        return isBlockHitBoxActive() ? blockHitBox
                : isHeadBlockHitBoxActive() ? headBlockHitBox : null;
    }
    @Override
    public boolean isDefaultHitBoxActive() {
        // MB 目前只有攻擊與攔網判定；攔網改由獨立的 blockHitBox 負責。
        return false;
    }
}
