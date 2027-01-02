import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.event.KeyEvent;
import javax.swing.JPanel;
import controller.KeyboardController;
import model.GameConfig;
import model.GameModel;
import model.effect.BlockTouchEffect;
import model.TeamInput;
import model.ball.Ball;
import model.ball.NetHitBox;
import model.player.AttackHitBox;
import model.player.BackPlayer;
import model.player.HitBox;
import model.player.Player;
import model.player.PlayerAction;
import model.player.QuickAttacker;
import model.player.Team;
import model.player.WingSpiker;
import model.rally.RallyContactHandler;
import model.rally.ScoringLogic;
import model.serve.ServeState;
import network.Packet;
import network.UdpCodec;
import view.CourtRenderer;
import view.GameRenderer;

/** 以純 Java 執行主要回合規則與同步狀態的回歸檢查。 */
public class GameplayFlowTest {
    public static void main(String[] args) throws Exception {
        testBackPlayerDrawnAboveAllOtherPlayers();
        testBlockTouchHintLifetimeAndRendering();
        testRenderFrameIsDetached();
        testInitialHitBoxMirrors();
        testInvalidGeometryIsRejected();
        testEndLineBallContact();
        testRemovedShortFlatCombination();
        testDiveSelectsSlowFloorBounceSpin();
        testServeReceptionAndMbChoice();
        testWingApproachPositionAndBlockJumpCount();
        testBackPlayerBothDirectionsStayIdle();
        testWingDiveBeforeFirstReception();
        testBlueControlsRetainNumpadMappings();
        testBlueDirectionMirrors();
        testAirSetRequiresBothDirectionKeys();
        testBlockOnlyOnceAndSetterThirdTouch();
        testAttackCanHoldSecondPressUntilBallArrives();
        testNoSwingForPreviousHitter();
        testAttackOnLandingFrame();
        testLandingFrameKeepsTakeoffFault();
        testVerticalPassHasNoHorizontalDrift();
        testEstimatedPassKeepsDiscreteReceiveTolerance();
        testFocusLossClearsKeys();
        testCatchUpIsBounded();
        testGameLoopStopsAfterClose();
        testGamePanelRejectsSerialization();
        testRestartClearsEveryAction();
        testDiveCanSaveOnLandingFrame();
        testClientWaitsForAuthoritativeSwing();
        testAttackPressBeforeBallMovesIntoHitBox();
        testAirSetAfterTakeoff();
        testWingAirSetMirrors();
        testSetterQuickSetApex();
        testServeFaults();
        testServeLandingAndServingTeamContacts();
        testBackRowAttackOnThreeMeterLine();
        testBackRowAirSetIgnoresThreeMeterLine();
        testBackJumpSpeedChosenAtTakeoff();
        testJumpServeFlow();
        testServePlayerCenters();
        testNetworkServeKeyMustBeReleasedBeforeDive();
        testNetCollisionAfterPoint();
        testNetRoundedTopCollision();
        testClientPredictionDoesNotResolveCollisions();
        testScorePhasesAndReleaseGate();
        testFormalScoringBothSides();
        testFinalPointStopsBeforeNextServe();
        testBackRunAcceleration();
        testMbHeadBlockAndTouchOut();
        testHandBlockMinimumSpeed();
        testHandBlockDebugFrame();
        testWingReturnCanReceive();
        testAttackLockAndPossession();
        testNetAppearanceAndFlash();
        System.out.println("GameplayFlowTest passed");
    }

    private static void testBackPlayerDrawnAboveAllOtherPlayers() {
        GameModel model = new GameModel();
        for (Player player : model.redTeam.getPlayers()) {
            player.x = -500;
            player.assetName = "missing-red-layer-test.png";
        }
        for (Player player : model.blueTeam.getPlayers()) {
            player.x = -500;
            player.assetName = "missing-blue-layer-test.png";
        }

        model.redTeam.backPlayer.x = 200;
        model.redTeam.backPlayer.y = 200;
        model.blueTeam.wingSpiker.x = 200;
        model.blueTeam.wingSpiker.y = 200;
        checkRenderedPlayerColor(model, new Color(220, 90, 90), "紅隊後排應蓋住藍隊 WS");

        model.redTeam.backPlayer.x = -500;
        model.blueTeam.wingSpiker.x = -500;
        model.redTeam.setter.x = 200;
        model.redTeam.setter.y = 200;
        model.blueTeam.backPlayer.x = 200;
        model.blueTeam.backPlayer.y = 200;
        checkRenderedPlayerColor(model, new Color(80, 125, 220), "藍隊後排應蓋住紅隊 S");
    }

    private static void checkRenderedPlayerColor(GameModel model, Color expected, String message) {
        BufferedImage canvas = new BufferedImage(
                GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = canvas.createGraphics();
        try {
            new GameRenderer().render(graphics, model);
        } finally {
            graphics.dispose();
        }
        check(canvas.getRGB(250, 250) == expected.getRGB(), message);
    }

    private static void testRenderFrameIsDetached() throws Exception {
        GameModel model = new GameModel();
        model.spikeEffect.startSpikeTrail(true);
        model.spikeEffect.addTrailPoint(123, 456);
        model.spikeEffect.spawnSmoke(200, GameConfig.FLOOR_Y);
        view.RenderFrame frame = view.RenderFrame.capture(model, null);
        double originalX = frame.players().get(0).x();
        float originalShape = frame.smoke().get(0).blobs().get(0).shape().get(0);
        model.redTeam.wingSpiker.x += 100;
        model.spikeEffect.getSmokeParticles().get(0).shapeOffset[0][0] = 99;
        model.spikeEffect.clear();
        check(frame.players().get(0).x() == originalX && frame.trail().get(0).x() == 123
                        && frame.smoke().get(0).blobs().get(0).shape().get(0) == originalShape,
                "畫面資料深複製角色、軌跡、煙霧形狀，不持有模型集合或陣列");
        boolean immutable = false;
        try { frame.players().clear(); } catch (UnsupportedOperationException expected) { immutable = true; }
        check(immutable, "發布後的畫面集合不可修改");

        var published = new java.util.concurrent.atomic.AtomicReference<>(frame);
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread writer = new Thread(() -> {
            try {
                for (int i = 0; i < 500; i++) {
                    model.redTeam.wingSpiker.x = i;
                    model.spikeEffect.startSpikeTrail(true);
                    model.spikeEffect.addTrailPoint(i, 400);
                    model.spikeEffect.update();
                    published.set(view.RenderFrame.capture(model, null));
                }
            } catch (Throwable exception) { failure.set(exception); }
        }, "render-frame-test-writer");
        BufferedImage canvas = new BufferedImage(GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = canvas.createGraphics();
        writer.start();
        try {
            GameRenderer renderer = new GameRenderer();
            for (int i = 0; i < 40; i++) renderer.render(graphics, published.get());
        } finally {
            graphics.dispose();
            writer.join(2_000);
        }
        check(!writer.isAlive() && failure.get() == null, "更新與繪圖交錯時不遍歷同一可變特效集合");
    }

    private static void testDiveSelectsSlowFloorBounceSpin() {
        GameModel model = new GameModel();
        model.redTeam.backPlayer.diving = true;
        model.ball.x = model.redTeam.backPlayer.hitBox.getCenterX();
        model.ball.y = model.redTeam.backPlayer.hitBox.getCenterY();
        model.ball.useFastFloorBounceSpin();

        new RallyContactHandler(model).collideTeam(model.redTeam, true, new TeamInput());

        check(!model.ball.usesFastFloorBounceSpin(), "撲球接球選擇慢速落地旋轉");
    }

    private static void testInvalidGeometryIsRejected() {
        Player player = new Team(true).backPlayer;
        Runnable[] invalid = {
            () -> player.hitBox.set(0, 0, -1, 10, 0, 0, 0),
            () -> player.attackHitBox.set(0, 0, Double.NaN, 10),
            () -> new model.ball.BlockSurface(8, 8, 30, 2, 1, .3),
            () -> new model.ball.BlockSurface(8, 47, 30, Double.NaN, 1, .3),
            () -> new model.ball.BlockSurface(8, 47, 30, 2, 1, 0),
            () -> new NetHitBox().set(600, 400, 0, 100)
        };
        for (Runnable change : invalid) {
            boolean rejected = false;
            try { change.run(); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "非法碰撞框設定明確失敗，不讓 NaN／零尺寸進入幾何運算");
        }
    }

    private static void testInitialHitBoxMirrors() {
        Team red = new Team(true);
        Team blue = new Team(false);

        checkMirroredHitBox(red.backPlayer.hitBox, blue.backPlayer.hitBox, "後排一般框");
        checkMirroredHitBox(red.setter.hitBox, blue.setter.hitBox, "舉球員一般框");
        checkMirroredHitBox(red.wingSpiker.hitBox, blue.wingSpiker.hitBox, "WS 一般框");
        checkMirroredHitBox(red.quickAttacker.blockHitBox,
                blue.quickAttacker.blockHitBox, "MB 攔網框");

        checkMirroredAttackHitBox(red.backPlayer.attackHitBox,
                blue.backPlayer.attackHitBox, "後排攻擊框");
        checkMirroredAttackHitBox(red.quickAttacker.attackHitBox,
                blue.quickAttacker.attackHitBox, "MB 攻擊框");
        checkMirroredAttackHitBox(red.wingSpiker.attackHitBox,
                blue.wingSpiker.attackHitBox, "WS 攻擊框");
        check(red.wingSpiker.hitBox.offsetX == 30 && blue.wingSpiker.hitBox.offsetX == 45,
                "WS 一般框採目前紅藍偏移設定");
    }

    private static void testWingApproachPositionAndBlockJumpCount() {
        Team red = new Team(true);
        Team blue = new Team(false);
        double netX = GameConfig.NET_X;
        check(Math.abs(netX - (red.wingSpiker.x + red.wingSpiker.imageWidth / 2.0)
                - (180.0 + 1.0 / 6.0)) < 0.001, "紅隊 WS 中心距網 180.17");
        check(Math.abs((blue.wingSpiker.x + blue.wingSpiker.imageWidth / 2.0)
                - netX - (180.0 + 1.0 / 6.0)) < 0.001, "藍隊 WS 中心鏡像距網 180.17");
        for (boolean redSide : new boolean[] {true, false}) {
            WingSpiker wing = (redSide ? red : blue).wingSpiker;
            TeamInput input = new TeamInput();
            input.wingActionPressed = true;
            input.hasFirstRegularTouch = true;
            wing.update(input);
            for (int frame = 0; frame < 16; frame++) wing.update(input);
            double distance = Math.abs(netX - (wing.x + wing.imageWidth / 2.0));
            check(wing.getAction() == PlayerAction.ATTACK_READY
                    && Math.abs(distance - (60.0 + 1.0 / 6.0)) < 0.001,
                    "WS 兩隊鏡像站位、16 幀動畫與 15 幀實際位移");
        }

        QuickAttacker mb = new QuickAttacker("player 1 MB.png", 100, GameConfig.PLAYER_BASE_Y, true);
        TeamInput input = new TeamInput();
        input.mbActionPressed = true;
        mb.update(input);
        check(mb.getCountedBlockJumps() == 0, "對手接第一球前的攔網不計次");
        for (int frame = 0; frame < 90; frame++) mb.update(new TeamInput());
        input.opponentHasFirstRegularTouch = true;
        mb.update(input);
        check(mb.getCountedBlockJumps() == 1
                && Math.abs(mb.vy - (GameConfig.MB_JUMP_VELOCITY_Y + GameConfig.GRAVITY)) < 0.001,
                "對手接第一球後第一次攔網完整起跳");
        for (int frame = 0; frame < 90; frame++) mb.update(new TeamInput());
        input.opponentHasFirstRegularTouch = false;
        mb.update(input);
        check(mb.getCountedBlockJumps() == 2
                && Math.abs(mb.vy - (GameConfig.MB_JUMP_VELOCITY_Y
                        * GameConfig.MB_REPEAT_BLOCK_JUMP_SPEED_MULTIPLIER + GameConfig.GRAVITY)) < 0.001,
                "第二次攔網速度乘 0.9，球過網後仍保留次數");
        for (int frame = 0; frame < 90; frame++) mb.update(new TeamInput());
        input.hasFirstRegularTouch = true;
        mb.update(input);
        check(mb.getAction() == PlayerAction.ATTACK_READY
                && mb.getCountedBlockJumps() == 2
                && Math.abs(mb.vy - (GameConfig.MB_JUMP_VELOCITY_Y + GameConfig.GRAVITY)) < 0.001,
                "MB 攻擊不計攔網次數，也不降低起跳速度");
        mb.resetBlockJumpCount();
        check(mb.getCountedBlockJumps() == 0 && !mb.hasSeenOpponentFirstTouch(),
                "新一球攔網次數歸零");

        GameModel rally = new GameModel();
        rally.recordRegularHit(false, rally.blueTeam.backPlayer);
        QuickAttacker redMb = rally.redTeam.quickAttacker;
        check(redMb.hasSeenOpponentFirstTouch(), "藍隊第一顆一般接球啟用紅隊 MB 攔網計數");
        redMb.applyBlockJumpState(2, true);
        rally.recordRegularHit(false, rally.blueTeam.setter);
        check(redMb.getCountedBlockJumps() == 2, "對手第二顆一般觸球不重新計數");
        rally.resetCounters(); // 同一來回，球過網後既有三觸歸零。
        check(redMb.getCountedBlockJumps() == 2, "單純過網不重新計數");
        rally.recordRegularHit(false, rally.blueTeam.backPlayer);
        check(redMb.getCountedBlockJumps() == 0 && redMb.hasSeenOpponentFirstTouch(),
                "同一來回藍隊再次接起第一顆時，紅隊 MB 攔網重新從第一次計算");
        rally.blueTeam.quickAttacker.applyBlockJumpState(2, true);
        rally.resetCounters();
        rally.recordRegularHit(true, rally.redTeam.backPlayer);
        check(rally.blueTeam.quickAttacker.getCountedBlockJumps() == 0,
                "紅隊接起第一顆時，藍隊 MB 也鏡像重新計數");
    }

    private static void testBackPlayerBothDirectionsStayIdle() {
        for (boolean redSide : new boolean[] {true, false}) {
            BackPlayer player = (redSide ? new Team(true) : new Team(false)).backPlayer;
            TeamInput both = new TeamInput();
            both.backLeft = true;
            both.backRight = true;
            double initialX = player.x;
            player.update(both);
            check(player.x == initialX && player.vx == 0
                            && player.getAction() == PlayerAction.IDLE
                            && player.assetName.contains("back.png"),
                    "後排同時按左右鍵時原地顯示站立圖片");

            TeamInput move = new TeamInput();
            move.backRight = true;
            player.update(move);
            check(player.getAction() == PlayerAction.RUN_LOOP, "單方向仍可跑步");
            double movedX = player.x;
            player.update(both);
            check(player.x == movedX && player.vx == 0
                            && player.getAction() == PlayerAction.IDLE
                            && player.assetName.contains("back.png"),
                    "跑步途中同時按左右鍵會立即切回站立圖片");
        }
    }

    private static void checkMirroredHitBox(HitBox red, HitBox blue, String name) {
        check(red.offsetX + red.width + blue.offsetX == GameConfig.PLAYER_IMAGE_WIDTH
                        && red.offsetY == blue.offsetY
                        && red.width == blue.width && red.height == blue.height
                        && red.arcWidth == blue.arcWidth && red.arcHeight == blue.arcHeight
                        && red.rotationDegrees == -blue.rotationDegrees,
                name + "左右幾何鏡像");
    }

    private static void checkMirroredAttackHitBox(AttackHitBox red, AttackHitBox blue, String name) {
        check(red.offsetX + red.width + blue.offsetX == GameConfig.PLAYER_IMAGE_WIDTH
                        && red.offsetY == blue.offsetY
                        && red.width == blue.width && red.height == blue.height,
                name + "左右幾何鏡像");
    }

    private static void testRemovedShortFlatCombination() {
        GameModel model = new GameModel();
        model.recordRegularHit(false, model.blueTeam.backPlayer);
        QuickAttacker attacker = model.redTeam.quickAttacker;
        attacker.jumping = true;
        attacker.startAttackSwingAnimation();
        model.ball.x = attacker.attackHitBox.getCenterX();
        model.ball.y = attacker.attackHitBox.getCenterY();
        attacker.captureAttackAttemptBallOverlap(model.ball);

        TeamInput input = new TeamInput();
        input.mbActionPressed = true;
        input.spikeShort = true;
        input.spikeFlat = true;
        new RallyContactHandler(model).collideTeam(model.redTeam, true, input);

        check(model.ball.vx == GameConfig.FLAT_SPIKE_HORIZONTAL_SPEED
                        && model.ball.vy == GameConfig.FLAT_SPIKE_VELOCITY_Y,
                "同時按短球與平打不再使用專屬球速，依平打處理");
    }

    private static void testServeReceptionAndMbChoice() throws Exception {
        GameModel model = new GameModel();
        TeamInput serve = new TeamInput();
        serve.servePressed = true;
        model.update(serve, new TeamInput());
        check(!model.isServeReceptionComplete(), "發球本身不算接發第一球");
        check(model.getHitCount(true) == 0 && model.getHitCount(false) == 0, "發球不計次");

        model.recordRegularHit(false, model.blueTeam.backPlayer);
        check(model.isServeReceptionComplete(), "接發方一般碰撞完成第一球");
        check(model.getHitCount(false) == 1, "第一次一般碰撞計為第一球");
        model.resetCounters();
        check(model.isServeReceptionComplete(), "球過網歸零不應重啟發球犯規判定");

        QuickAttacker blocker = new QuickAttacker("player 1 MB.png", 100, 100, true);
        TeamInput firstTouchPending = new TeamInput();
        firstTouchPending.mbActionPressed = true;
        blocker.update(firstTouchPending);
        check(blocker.getAction() == PlayerAction.BLOCK, "本次球權尚無第一球時 MB 攔網");
        check(blocker.vy == GameConfig.MB_JUMP_VELOCITY_Y + GameConfig.GRAVITY,
                "MB 攔網使用獨立起跳速度");

        QuickAttacker attacker = new QuickAttacker("player 1 MB.png", 100, 100, true);
        TeamInput firstTouchCompleted = new TeamInput();
        firstTouchCompleted.mbActionPressed = true;
        firstTouchCompleted.hasFirstRegularTouch = true;
        attacker.update(firstTouchCompleted);
        check(attacker.getAction() == PlayerAction.ATTACK_READY, "本次球權第一球後 MB 準備攻擊");
        check(attacker.vy == GameConfig.MB_JUMP_VELOCITY_Y + GameConfig.GRAVITY,
                "MB 攻擊使用相同的獨立起跳速度");

        TeamInput setterInput = new TeamInput();
        setterInput.setterJump = true;
        model.redTeam.setter.update(setterInput);
        check(model.redTeam.setter.vy == GameConfig.SETTER_JUMP_VELOCITY_Y + GameConfig.GRAVITY,
                "Setter 使用自己的起跳速度");

        TeamInput wingInput = new TeamInput();
        wingInput.wingActionPressed = true;
        wingInput.hasFirstRegularTouch = true;
        model.blueTeam.wingSpiker.update(wingInput);
        check(model.blueTeam.wingSpiker.getAction() == PlayerAction.RUN_APPROACH,
                "接發方 WS 在等待發球時也可助跑");
        for (int frame = 0; frame < 30
                && model.blueTeam.wingSpiker.getAction() == PlayerAction.RUN_APPROACH; frame++) {
            model.blueTeam.wingSpiker.update(wingInput);
        }
        check(model.blueTeam.wingSpiker.getAction() == PlayerAction.ATTACK_READY
                        && model.blueTeam.wingSpiker.vy == GameConfig.WS_JUMP_VELOCITY_Y,
                "WS 助跑結束後使用自己的起跳速度");

        byte[] snapshot = UdpCodec.welcome(1, 2, true, 3, Packet.CompactState.from(model));
        UdpCodec.Welcome received = (UdpCodec.Welcome) UdpCodec.decode(snapshot, snapshot.length);
        GameModel copy = new GameModel();
        received.state.applyTo(copy);
        check(copy.isServeReceptionComplete(), "網路快照保留已接起發球狀態");
    }

    private static void testSetterQuickSetApex() {
        checkQuickSetApex(true, 0);
        checkQuickSetApex(false, 0);
        checkQuickSetApex(true, 80);
        checkQuickSetApex(false, 80);

        for (int previousTouches : new int[]{0, 2}) {
            GameModel defaultModel = prepareSetterTouch(true, previousTouches, 0);
            GameModel shortPressedModel = prepareSetterTouch(true, previousTouches, 0);
            new RallyContactHandler(defaultModel).collideTeam(
                    defaultModel.redTeam, true, new TeamInput());
            TeamInput shortPressed = new TeamInput();
            shortPressed.spikeShort = true;
            new RallyContactHandler(shortPressedModel).collideTeam(
                    shortPressedModel.redTeam, true, shortPressed);

            check(Math.abs(defaultModel.ball.vx - shortPressedModel.ball.vx) < 1e-9
                            && Math.abs(defaultModel.ball.vy - shortPressedModel.ball.vy) < 1e-9,
                    "Setter 第一或第三球按 S 仍走原本球路");
        }

        GameModel regularSet = prepareSetterTouch(true, 1, 0);
        new RallyContactHandler(regularSet).collideTeam(
                regularSet.redTeam, true, new TeamInput());
        double highestY = Double.POSITIVE_INFINITY;
        for (int frame = 0; frame < 80; frame++) {
            regularSet.ball.update();
            highestY = Math.min(highestY, regularSet.ball.y);
        }
        check(Math.abs(highestY - GameConfig.SETTER_SET_APEX_Y) < 1e-9,
                "Setter 第二球未按 S 仍維持原本舉球高度");
    }

    private static void checkQuickSetApex(boolean redSide, double setterRise) {
        GameModel model = prepareSetterTouch(redSide, 1, setterRise);
        TeamInput input = new TeamInput();
        input.spikeShort = true;
        new RallyContactHandler(model).collideTeam(
                redSide ? model.redTeam : model.blueTeam, redSide, input);

        double targetX = redSide
                ? GameConfig.RED_QUICK_SET_APEX_X
                : GameConfig.BLUE_QUICK_SET_APEX_X;
        double targetY = GameConfig.QUICK_SET_APEX_Y;
        double highestY = Double.POSITIVE_INFINITY;
        boolean passedTarget = false;
        for (int frame = 0; frame < 80; frame++) {
            model.ball.update();
            highestY = Math.min(highestY, model.ball.y);
            if (Math.abs(model.ball.x - targetX) < 1e-9
                    && Math.abs(model.ball.y - targetY) < 1e-9) {
                passedTarget = true;
            }
        }
        check(passedTarget && Math.abs(highestY - targetY) < 1e-9,
                "紅藍快攻舉球每次均在最高點通過指定球心座標");
        check(model.getHitCount(redSide) == 2, "快攻舉球仍計為 Setter 的第二球");
    }

    private static GameModel prepareSetterTouch(boolean redSide, int previousTouches,
                                                double setterRise) {
        GameModel model = new GameModel();
        model.recordRegularHit(false, model.blueTeam.backPlayer);
        model.resetCounters();
        Team team = redSide ? model.redTeam : model.blueTeam;
        for (int touch = 0; touch < previousTouches; touch++) {
            model.recordHit(redSide, team.backPlayer);
        }
        team.setter.y -= setterRise;
        model.ball.x = team.setter.hitBox.getCenterX();
        model.ball.y = team.setter.hitBox.getY() - model.ball.radius / 2;
        return model;
    }

    private static void testBackRowAttackOnThreeMeterLine() {
        double redLine = GameConfig.NET_X - GameConfig.THREE_METER_PX;
        double blueLine = GameConfig.NET_X + GameConfig.THREE_METER_PX;
        checkBackRowAttackFault(true, redLine, true);
        checkBackRowAttackFault(false, blueLine, true);
        checkBackRowAttackFault(true, Math.nextDown(redLine), false);
        checkBackRowAttackFault(false, Math.nextUp(blueLine), false);
    }

    private static void checkBackRowAttackFault(boolean redSide, double jumpStartCenterX, boolean expectedFault) {
        GameModel model = new GameModel();
        model.recordRegularHit(false, model.blueTeam.setter);
        Team team = redSide ? model.redTeam : model.blueTeam;
        Player backPlayer = team.backPlayer;
        backPlayer.jumping = true;
        backPlayer.startAttackSwingAnimation();
        backPlayer.jumpStartCenterX = jumpStartCenterX;
        model.ball.x = backPlayer.attackHitBox.getCenterX();
        model.ball.y = backPlayer.attackHitBox.getCenterY();
        backPlayer.captureAttackAttemptBallOverlap(model.ball);

        new RallyContactHandler(model).collideTeam(team, redSide, new TeamInput());

        check((model.redScore + model.blueScore == 1) == expectedFault
                        && ("後排三米線".equals(model.transientMessage)) == expectedFault,
                (redSide ? "紅隊" : "藍隊") + "後排起跳中心在三米線上的判定");
    }

    private static void testServeFaults() {
        GameModel attackModel = new GameModel();
        QuickAttacker attacker = attackModel.redTeam.quickAttacker;
        attacker.jumping = true;
        attacker.startAttackSwingAnimation();
        attackModel.ball.x = attacker.attackHitBox.getCenterX();
        attackModel.ball.y = attacker.attackHitBox.getCenterY();
        attacker.captureAttackAttemptBallOverlap(attackModel.ball);
        TeamInput attackInput = new TeamInput();
        attackInput.mbActionPressed = true;
        new RallyContactHandler(attackModel).collideTeam(attackModel.redTeam, true, attackInput);
        check(attackModel.blueScore == 1 && "發球犯規".equals(attackModel.transientMessage),
                "接發前攻擊框碰球由攻擊方犯規");
        check(attackModel.getHitCount(true) == 0, "違規攻擊不計為一般觸球");

        GameModel receivingAttackModel = new GameModel();
        QuickAttacker receivingAttacker = receivingAttackModel.blueTeam.quickAttacker;
        receivingAttacker.jumping = true;
        receivingAttacker.startAttackSwingAnimation();
        receivingAttackModel.ball.x = receivingAttacker.attackHitBox.getCenterX();
        receivingAttackModel.ball.y = receivingAttacker.attackHitBox.getCenterY();
        receivingAttacker.captureAttackAttemptBallOverlap(receivingAttackModel.ball);
        new RallyContactHandler(receivingAttackModel).collideTeam(
                receivingAttackModel.blueTeam, false, attackInput);
        check(receivingAttackModel.redScore == 1
                        && "發球犯規".equals(receivingAttackModel.transientMessage),
                "接發前接發方攻擊框碰球也判發球犯規");

        GameModel blockModel = new GameModel();
        QuickAttacker blocker = blockModel.redTeam.quickAttacker;
        TeamInput blockInput = new TeamInput();
        blockInput.mbActionPressed = true;
        for (int frame = 0; frame < 15; frame++) blocker.update(blockInput);
        check(blocker.isBlockHitBoxActive(), "攔網第二幀啟用攔網框");
        blockModel.redTeam.setter.x = -500;
        blockModel.redTeam.wingSpiker.x = -500;
        blockModel.ball.x = blocker.blockHitBox.getCenterX() - 4;
        blockModel.ball.y = blocker.blockHitBox.getCenterY();
        blockModel.ball.vx = 8;
        double beforeBlockX = blockModel.ball.x;
        new RallyContactHandler(blockModel).collideTeam(blockModel.redTeam, true, blockInput);
        check(blockModel.blueScore == 1 && "發球犯規".equals(blockModel.transientMessage),
                "接發前發球方攔球也判發球犯規");
        check(blockModel.getHitCount(true) == 0, "違規攔網不計次");
        check(blockModel.ball.x < beforeBlockX && blockModel.ball.vx < 0,
                "發球犯規的攔網接觸仍推開並反彈球");

        GameModel receivingBlockModel = new GameModel();
        QuickAttacker receivingBlocker = receivingBlockModel.blueTeam.quickAttacker;
        for (int frame = 0; frame < 15; frame++) receivingBlocker.update(blockInput);
        receivingBlockModel.blueTeam.setter.x = 1500;
        receivingBlockModel.blueTeam.wingSpiker.x = 1500;
        receivingBlockModel.ball.x = receivingBlocker.blockHitBox.getCenterX();
        receivingBlockModel.ball.y = receivingBlocker.blockHitBox.getCenterY();
        new RallyContactHandler(receivingBlockModel).collideTeam(
                receivingBlockModel.blueTeam, false, blockInput);
        check(receivingBlockModel.redScore == 1 && "發球犯規".equals(receivingBlockModel.transientMessage),
                "接發前接發方攔球也判發球犯規");

        GameModel legalBlockModel = new GameModel();
        QuickAttacker legalBlocker = legalBlockModel.blueTeam.quickAttacker;
        for (int frame = 0; frame < 15; frame++) legalBlocker.update(blockInput);
        legalBlockModel.recordRegularHit(false, legalBlockModel.blueTeam.backPlayer);
        legalBlockModel.blueTeam.setter.x = 1500;
        legalBlockModel.blueTeam.wingSpiker.x = 1500;
        legalBlockModel.ball.x = legalBlocker.blockHitBox.getCenterX();
        legalBlockModel.ball.y = legalBlocker.blockHitBox.getCenterY();
        new RallyContactHandler(legalBlockModel).collideTeam(
                legalBlockModel.blueTeam, false, blockInput);
        check(legalBlockModel.redScore == 0 && legalBlockModel.blueScore == 0,
                "第一次正常接發後，既有攔網動作不會判發球犯規");
        check(legalBlockModel.getHitCount(false) == 1, "攔網接觸完全不計次");
    }

    private static void testServeLandingAndServingTeamContacts() {
        for (boolean redSide : new boolean[]{true, false}) {
            double ownCourtX = redSide ? GameConfig.COURT_LEFT_X + 40
                    : GameConfig.COURT_RIGHT_X - 40;
            double opponentCourtX = redSide ? GameConfig.COURT_RIGHT_X - 40
                    : GameConfig.COURT_LEFT_X + 40;
            for (double landingX : new double[]{ownCourtX, opponentCourtX,
                    GameConfig.COURT_LEFT_X - 20, GameConfig.COURT_RIGHT_X + 20}) {
                GameModel model = launchedNormalServeModel(redSide);
                model.ball.x = landingX;
                model.ball.y = GameConfig.FLOOR_Y - model.ball.radius - 1;
                model.ball.vx = 0;
                model.ball.vy = 2;
                updateOnlySide(model, redSide, new TeamInput());
                String expected = landingX == ownCourtX ? "發球犯規"
                        : landingX == opponentCourtX ? "IN" : "OUT";
                check(expected.equals(model.transientMessage)
                                && (redSide ? model.blueScore : model.redScore)
                                        == (landingX == opponentCourtX ? 0 : 1),
                        "一般發球落地依本場、對場與界外分類: red=" + redSide
                                + " x=" + landingX);
            }

            double leftTouch = GameConfig.COURT_LEFT_X
                    - GameConfig.COURT_LINE_WIDTH / 2.0 - GameConfig.BALL_RADIUS;
            double rightTouch = GameConfig.COURT_RIGHT_X
                    + GameConfig.COURT_LINE_WIDTH / 2.0 + GameConfig.BALL_RADIUS;
            for (double landingX : new double[]{leftTouch, rightTouch,
                    leftTouch - 0.25, rightTouch + 0.25}) {
                GameModel model = launchedNormalServeModel(redSide);
                model.ball.x = landingX;
                model.ball.y = GameConfig.FLOOR_Y - model.ball.radius - 1;
                model.ball.vx = 0;
                model.ball.vy = 2;
                updateOnlySide(model, redSide, new TeamInput());
                boolean lineTouch = landingX == leftTouch || landingX == rightTouch;
                boolean ownLine = redSide ? landingX == leftTouch : landingX == rightTouch;
                String expected = !lineTouch ? "OUT" : ownLine ? "發球犯規" : "IN";
                check(expected.equals(model.transientMessage),
                        "發球壓到底線外緣仍算界內，完全離線才是 OUT: red=" + redSide
                                + " x=" + landingX);
            }

            for (int playerIndex : new int[]{0, 1, 3}) {
                GameModel model = launchedNormalServeModel(redSide);
                Team team = redSide ? model.redTeam : model.blueTeam;
                Player player = team.getPlayers()[playerIndex];
                for (Player other : team.getPlayers()) {
                    if (other != player) other.x = -1000;
                }
                model.ball.x = player.hitBox.getCenterX();
                model.ball.y = player.hitBox.getCenterY();
                new RallyContactHandler(model).collideTeam(team, redSide, new TeamInput());
                check("發球犯規".equals(model.transientMessage)
                                && (redSide ? model.blueScore : model.redScore) == 1
                                && model.getHitCount(redSide) == 0,
                        "接發前發球方一般碰撞立即犯規: red=" + redSide
                                + " player=" + playerIndex);
            }

            GameModel afterReception = launchedNormalServeModel(redSide);
            Team servingTeam = redSide ? afterReception.redTeam : afterReception.blueTeam;
            Team receivingTeam = redSide ? afterReception.blueTeam : afterReception.redTeam;
            afterReception.recordRegularHit(!redSide, receivingTeam.backPlayer);
            afterReception.ball.x = servingTeam.setter.hitBox.getCenterX();
            afterReception.ball.y = servingTeam.setter.hitBox.getCenterY();
            new RallyContactHandler(afterReception).collideTeam(
                    servingTeam, redSide, new TeamInput());
            check(afterReception.redScore == 0 && afterReception.blueScore == 0
                            && afterReception.getHitCount(redSide) == 1,
                    "接發方完成第一次一般接球後，發球方恢復正常觸球");
        }
    }

    private static GameModel launchedNormalServeModel(boolean redSide) {
        GameModel model = jumpServeModel(redSide);
        TeamInput input = new TeamInput();
        input.servePressed = true;
        updateOnlySide(model, redSide, input);
        check(model.getServeHandler().hasLaunchedServe() && !model.isRallyOverForNetwork()
                        && model.getServeHandler().canTeamCollideWithBall(redSide),
                "出手當幀不誤判自己碰球，後續開放發球方碰撞以裁決犯規");
        return model;
    }

    private static void testEndLineBallContact() {
        check(GameConfig.COURT_LEFT_X == 100 && GameConfig.COURT_RIGHT_X == 1100
                        && GameConfig.COURT_LINE_WIDTH == 3,
                "底線座標與 3 像素線寬固定為目前繪製規格");
        double leftTouch = GameConfig.COURT_LEFT_X
                - GameConfig.COURT_LINE_WIDTH / 2.0 - GameConfig.BALL_RADIUS;
        double rightTouch = GameConfig.COURT_RIGHT_X
                + GameConfig.COURT_LINE_WIDTH / 2.0 + GameConfig.BALL_RADIUS;
        check(ScoringLogic.isBallInCourt(leftTouch, GameConfig.BALL_RADIUS)
                        && ScoringLogic.isBallInCourt(rightTouch, GameConfig.BALL_RADIUS)
                        && !ScoringLogic.isBallInCourt(leftTouch - 0.25, GameConfig.BALL_RADIUS)
                        && !ScoringLogic.isBallInCourt(rightTouch + 0.25, GameConfig.BALL_RADIUS),
                "球體剛碰到白線外緣算界內，左右判定完全鏡像");

        BufferedImage frame = new BufferedImage(
                GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = frame.createGraphics();
        try {
            new CourtRenderer().draw(graphics, false);
        } finally {
            graphics.dispose();
        }
        for (int lineX : new int[]{100, 1100}) {
            for (int x = lineX - 1; x <= lineX + 1; x++) {
                check(frame.getRGB(x, GameConfig.FLOOR_Y_PX + 20) == Color.WHITE.getRGB(),
                        "底線 x=" + lineX + " 實際繪製為 3 像素白線");
            }
        }
    }

    private static void testNetCollisionAfterPoint() {
        GameModel scoreModel = new GameModel();
        scoreModel.awardPointWithMessage(true, "IN");
        placeBallApproachingNet(scoreModel);
        scoreModel.update(new TeamInput(), new TeamInput());
        check(scoreModel.ball.vx < 0 && scoreModel.didBallHitNetThisFrame(),
                "得分後前 60 幀仍會撞網反彈");

        GameModel clientModel = new GameModel();
        Packet.CompactState.from(scoreModel).applyTo(clientModel);
        placeBallApproachingNet(clientModel);
        clientModel.updateForNetworkPrediction(new TeamInput(), true);
        check(clientModel.ball.vx == 8 && !clientModel.didBallHitNetThisFrame(),
                "Client 不自行判定撞網，球速等待 Server 快照");

        GameModel finalModel = new GameModel();
        finalModel.redScore = 24;
        finalModel.awardPointWithMessage(true, "IN");
        placeBallApproachingNet(finalModel);
        finalModel.update(new TeamInput(), new TeamInput());
        check(finalModel.ball.vx < 0 && finalModel.didBallHitNetThisFrame(),
                "賽末結果畫面仍會撞網反彈");
    }

    private static void placeBallApproachingNet(GameModel model) {
        model.ball.x = model.netHitBox.getLeft() - model.ball.radius - 2;
        model.ball.y = model.netHitBox.getTop() + 30;
        model.ball.vx = 8;
        model.ball.vy = 0;
    }

    private static void testAttackCanHoldSecondPressUntilBallArrives() {
        String[] roles = {"後排", "MB", "WS"};
        for (int role = 0; role < roles.length; role++) {
            GameModel early = new GameModel();
            TeamInput pressed = new TeamInput();
            Player attacker = prepareAttackReady(early, role, pressed);
            RallyContactHandler contacts = new RallyContactHandler(early);
            placeBallInAttackHitBox(early, attacker);
            early.ball.vx = 0;
            attacker.captureAttackAttemptBallOverlap(early.ball);
            contacts.collideTeam(early.redTeam, true, pressed);
            check(early.getHitCount(true) == 1 && early.ball.vx == 0,
                    roles[role] + "：起跳鍵持續按住不會自動命中");

            attacker.update(new TeamInput());
            early.ball.x = -1000;
            early.ball.y = -1000;
            attacker.update(pressed);
            attacker.captureAttackAttemptBallOverlap(early.ball);
            check(attacker.getAction() == PlayerAction.ATTACK_READY,
                    roles[role] + "：第二次按鍵時球未進框，不空揮並保持準備狀態");
            placeBallInAttackHitBox(early, attacker);
            contacts.collideTeam(early.redTeam, true, pressed);
            check(early.getHitCount(true) == 1 && early.ball.vx == 0,
                    roles[role] + "：本幀角色更新後球才進框，不補算命中");
            attacker.update(pressed);
            attacker.captureAttackAttemptBallOverlap(early.ball);
            contacts.collideTeam(early.redTeam, true, pressed);
            check(early.getHitCount(true) == 2 && early.ball.vx > 0,
                    roles[role] + "：第二次按鍵持續按住，球進框後自動攻擊");

            GameModel timed = new GameModel();
            TeamInput timedPress = new TeamInput();
            Player timedAttacker = prepareAttackReady(timed, role, timedPress);
            timedAttacker.update(new TeamInput());
            placeBallInAttackHitBox(timed, timedAttacker);
            timedAttacker.update(timedPress);
            placeBallInAttackHitBox(timed, timedAttacker);
            timedAttacker.captureAttackAttemptBallOverlap(timed.ball);
            new RallyContactHandler(timed).collideTeam(timed.redTeam, true, timedPress);
            check(timed.getHitCount(true) == 2 && timed.ball.vx > 0,
                    roles[role] + "：球已在框內時第二次按鍵立即完成攻擊");

            GameModel cancelled = new GameModel();
            TeamInput cancelledPress = new TeamInput();
            Player cancelledAttacker = prepareAttackReady(cancelled, role, cancelledPress);
            cancelledAttacker.update(new TeamInput());
            cancelled.ball.x = -1000;
            cancelled.ball.y = -1000;
            cancelledAttacker.update(cancelledPress);
            cancelledAttacker.update(new TeamInput());
            placeBallInAttackHitBox(cancelled, cancelledAttacker);
            cancelledAttacker.update(new TeamInput());
            check(cancelledAttacker.getAction() == PlayerAction.ATTACK_READY
                            && !cancelledAttacker.hasValidAttackAttemptThisFrame(),
                    roles[role] + "：提早按攻擊後放開，不會繼續預約命中");
        }
    }

    private static void testNoSwingForPreviousHitter() {
        String[] roles = {"後排", "MB", "WS"};
        for (int role = 0; role < roles.length; role++) {
            GameModel model = new GameModel();
            model.getServeHandler().setWaitingForServe(false);
            TeamInput press = new TeamInput();
            Player attacker = prepareAttackReady(model, role, press);
            attackerRelease(attacker, model.ball);
            model.recordHit(true, attacker);
            placeBallInAttackHitBox(model, attacker);
            model.ball.vx = 0;
            model.ball.vy = 0;
            int previousTouches = model.getHitCount(true);
            model.update(press, new TeamInput());
            check(attacker.getAction() == PlayerAction.ATTACK_READY
                            && model.getHitCount(true) == previousTouches
                            && model.ball.vx == 0,
                    roles[role] + "：本隊上一位觸球者不可只播放揮臂卻不擊球");
        }
    }

    private static void testAttackOnLandingFrame() {
        String[] roles = {"後排", "MB", "WS"};
        for (int role = 0; role < roles.length; role++) {
            GameModel model = new GameModel();
            model.getServeHandler().setWaitingForServe(false);
            TeamInput press = new TeamInput();
            Player attacker = prepareAttackReady(model, role, press);
            attackerRelease(attacker, model.ball);
            attacker.y = GameConfig.PLAYER_BASE_Y - 0.1;
            attacker.vy = 5;
            attacker.jumping = true;
            placeBallInAttackHitBox(model, attacker);
            model.ball.vx = 0;
            model.ball.vy = 0;
            model.update(press, new TeamInput());
            check(!attacker.jumping && model.getHitCount(true) == 2 && model.ball.vx > 0,
                    roles[role] + "：落地同幀以落地前空中重疊完成攻擊");
        }
    }

    private static void testLandingFrameKeepsTakeoffFault() {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel model = new GameModel();
            model.getServeHandler().setRedServing(redSide);
            model.recordRegularHit(!redSide, (redSide ? model.blueTeam : model.redTeam).setter);
            Team team = redSide ? model.redTeam : model.blueTeam;
            Player back = team.backPlayer;
            back.jumping = true;
            back.jumpStartCenterX = GameConfig.NET_X + (redSide ? -1 : 1) * GameConfig.THREE_METER_PX;
            back.startAttackSwingAnimation();
            placeBallInAttackHitBox(model, back);
            back.captureAttackAttemptBallOverlap(model.ball);
            back.y = GameConfig.PLAYER_BASE_Y - .1;
            back.vy = 5;
            back.applyGravity();
            check(!back.jumping && Double.isNaN(back.jumpStartCenterX), "落地清理物理起跳狀態");
            new RallyContactHandler(model).collideTeam(team, redSide, new TeamInput());
            check("後排三米線".equals(model.transientMessage)
                            && (redSide ? model.blueScore : model.redScore) == 1,
                    "左右後排落地同幀仍依本次起跳位置判犯規");
        }
    }

    private static void testEstimatedPassKeepsDiscreteReceiveTolerance() {
        for (int direction : new int[]{-1, 1}) {
            Ball ball = new Ball(600, 500);
            double targetX = ball.x + direction * 100;
            var velocity = model.ball.BallTrajectory.estimateVelocityToTargetAtSpeed(
                    ball.x, ball.y, targetX, 500, 13, GameConfig.GRAVITY);
            ball.vx = velocity.x();
            ball.vy = velocity.y();
            int frames = 0;
            while ((targetX - ball.x) * direction > 0 && frames++ < 200) ball.update();
            check(frames < 200 && Math.abs(ball.y - 500) <= ball.radius + new Team(true).setter.hitBox.height / 2,
                    "保留原定速率估算時，左右離散球路仍在舉球員接球容差內");
        }
    }

    private static void testVerticalPassHasNoHorizontalDrift() {
        for (double x : new double[]{300, 900}) {
            for (double y : new double[]{100, 200, 300}) {
                model.ball.BallTrajectory.Velocity velocity = model.ball.BallTrajectory.estimateVelocityToTargetAtSpeed(x, 200, x, y, 13, .25);
                check(velocity.x() == 0 && velocity.y() == -13, "可達的垂直／同點球路不產生橫速");
                double height = 200;
                double vy = velocity.y();
                boolean reached = y == 200;
                for (int tick = 0; tick < 120; tick++) {
                    double previous = height;
                    vy += .25;
                    height += vy;
                    reached |= (previous - y) * (height - y) <= 0;
                }
                check(reached, "離散重力步進確實經過垂直目標高度");
            }
        }
    }

    private static void testGamePanelRejectsSerialization() throws Exception {
        GameModel model = new GameModel();
        view.GamePanel panel = new view.GamePanel(model,
                new controller.GameController(model, new KeyboardController()));
        boolean rejected = false;
        try (var bytes = new java.io.ByteArrayOutputStream();
             var output = new java.io.ObjectOutputStream(bytes)) {
            output.writeObject(panel);
        } catch (java.io.NotSerializableException expected) {
            rejected = true;
        }
        check(rejected, "持有對局與執行緒的畫面明確拒絕序列化，不產生無法恢復的視窗");
    }

    private static void testRestartClearsEveryAction() {
        for (PlayerAction action : PlayerAction.values()) {
            GameModel model = new GameModel();
            for (Team team : new Team[]{model.redTeam, model.blueTeam}) {
                for (Player player : team.getPlayers()) {
                    player.applyNetworkAction(action, player.assetName, 0);
                    player.jumping = true;
                    player.diving = true;
                    player.vx = 20;
                    player.vy = -10;
                    player.attackHitBox.enable();
                }
            }
            model.recordRegularHit(false, model.blueTeam.setter);
            model.recordBlock(true, model.redTeam.quickAttacker);
            model.lockAttack(true);
            model.lockAttack(false);
            model.spikeEffect.startSpikeTrail(true);
            model.spikeEffect.spawnSmoke(300, GameConfig.FLOOR_Y);
            model.matchOver = true;
            model.transientMessage = "old result";
            model.restart();
            for (Team team : new Team[]{model.redTeam, model.blueTeam}) {
                for (Player player : team.getPlayers()) {
                    check(player.getAction() == PlayerAction.IDLE && !player.jumping && !player.diving
                                    && !player.attackHitBox.enabled && player.vx == 0 && player.vy == 0,
                            "各角色從每種動作重開均回到乾淨待命狀態");
                }
            }
            check(!model.matchOver && model.redScore == 0 && model.blueScore == 0
                            && model.getHitCount(true) == 0 && model.getHitCount(false) == 0
                            && model.getLastHitTeam() == null && !model.hasBlocked(true)
                            && !model.isAttackLocked(true) && !model.isAttackLocked(false)
                            && model.transientMessage == null && model.spikeEffect.getSmokeParticles().isEmpty()
                            && model.getServeHandler().isWaitingForServe(),
                    "所有本地及 Server 對局重開不殘留上一局觸球、得分或特效");
        }
    }

    private static void testGameLoopStopsAfterClose() throws Exception {
        GameModel model = new GameModel();
        view.GamePanel panel = new view.GamePanel(model,
                new controller.GameController(model, new KeyboardController()));
        javax.swing.SwingUtilities.invokeAndWait(panel::startGameLoop);
        javax.swing.SwingUtilities.invokeAndWait(panel::stopGameLoop);
        long deadline = System.nanoTime() + 2_000_000_000L;
        boolean alive;
        do {
            alive = Thread.getAllStackTraces().keySet().stream()
                    .anyMatch(thread -> thread.isAlive() && thread.getName().equals("haikyuu-game-loop"));
            if (alive) Thread.sleep(5);
        } while (alive && System.nanoTime() < deadline);
        check(!alive, "EDT 關閉後遊戲迴圈實際退出，不只把執行緒參照清空");
    }

    private static void testCatchUpIsBounded() {
        model.FixedTickSchedule schedule = new model.FixedTickSchedule(0, 60);
        long late = 2_000_000_000L;
        for (int tick = 1; tick < model.FixedTickSchedule.MAX_CATCH_UP_TICKS; tick++) {
            check(!schedule.completeTick(late), "上限以內保留固定步進補跑");
        }
        check(schedule.completeTick(late) && schedule.nextDeadlineNanos() > late,
                "長停頓後補跑達上限就恢復等待，避免無限忙碌補跑");
        long deadline = schedule.nextDeadlineNanos();
        check(!schedule.completeTick(deadline) && schedule.nextDeadlineNanos() > deadline,
                "恢復後仍是一個正常固定 tick");
    }

    private static void testFocusLossClearsKeys() {
        KeyboardController keyboard = new KeyboardController();
        JPanel source = new JPanel();
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_SPACE, ' '));
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_RIGHT, KeyEvent.CHAR_UNDEFINED));
        keyboard.focusLost(new java.awt.event.FocusEvent(source, java.awt.event.FocusEvent.FOCUS_LOST));
        check(!keyboard.getRedInput().servePressed && !keyboard.getBlueInput().backRight,
                "焦點遺失清除兩隊按鍵，不讓缺少 keyReleased 的輸入殘留");
    }

    private static void testDiveCanSaveOnLandingFrame() {
        for (boolean redSide : new boolean[] {true, false}) {
            GameModel model = new GameModel();
            model.getServeHandler().setRedServing(!redSide);
            model.getServeHandler().setWaitingForServe(false);
            Player receiver = (redSide ? model.redTeam : model.blueTeam).backPlayer;
            model.ball.x = receiver.x + receiver.imageWidth / 2.0;
            model.ball.y = GameConfig.FLOOR_Y - model.ball.radius - 15;
            model.ball.vx = 0;
            model.ball.vy = 20;
            TeamInput dive = new TeamInput();
            dive.backDive = true;
            model.update(redSide ? dive : new TeamInput(), redSide ? new TeamInput() : dive);
            check(model.getHitCount(redSide) == 1 && !model.isRallyOverForNetwork()
                            && !model.didBallLandThisFrame(),
                    (redSide ? "紅隊" : "藍隊") + "撲球框在落地同幀碰球先完成接球");

            GameModel missed = new GameModel();
            missed.getServeHandler().setRedServing(!redSide);
            missed.getServeHandler().setWaitingForServe(false);
            Player standing = (redSide ? missed.redTeam : missed.blueTeam).backPlayer;
            missed.ball.x = standing.x + standing.imageWidth / 2.0;
            missed.ball.y = GameConfig.FLOOR_Y - missed.ball.radius - 15;
            missed.ball.vx = 0;
            missed.ball.vy = 20;
            missed.update(new TeamInput(), new TeamInput());
            check(missed.getHitCount(redSide) == 0 && missed.isRallyOverForNetwork()
                            && missed.didBallLandThisFrame(),
                    (redSide ? "紅隊" : "藍隊") + "沒有有效撲球框仍照常判落地");
        }
    }

    private static void testClientWaitsForAuthoritativeSwing() {
        GameModel model = new GameModel();
        model.getServeHandler().setWaitingForServe(false);
        TeamInput press = new TeamInput();
        Player attacker = prepareAttackReady(model, 1, press);
        attackerRelease(attacker, model.ball);
        placeBallInAttackHitBox(model, attacker);
        model.updateForNetworkPrediction(press, true);
        check(attacker.getAction() == PlayerAction.ATTACK_READY && model.getHitCount(true) == 1,
                "Client 只預約攻擊，不在 Server 確認前自行播放揮臂");
    }

    private static void testAttackPressBeforeBallMovesIntoHitBox() {
        GameModel model = new GameModel();
        model.getServeHandler().setWaitingForServe(false);
        model.recordRegularHit(false, model.blueTeam.backPlayer);
        model.recordRegularHit(true, model.redTeam.setter);
        model.ball.x = 100;
        model.ball.y = 300;
        model.ball.vx = 0;
        model.ball.vy = 0;

        TeamInput press = new TeamInput();
        press.mbActionPressed = true;
        model.update(press, new TeamInput());
        model.update(new TeamInput(), new TeamInput());
        QuickAttacker attacker = model.redTeam.quickAttacker;
        check(attacker.getAction() == PlayerAction.ATTACK_READY, "MB 已進入攻擊準備");

        model.ball.x = attacker.attackHitBox.getX() - model.ball.radius - 5;
        model.ball.y = attacker.attackHitBox.getCenterY();
        model.ball.vx = 12;
        model.ball.vy = -GameConfig.GRAVITY;
        model.update(press, new TeamInput());
        check(attacker.getAction() == PlayerAction.ATTACK_READY && model.getHitCount(true) == 1,
                 "按鍵時球在框外，即使本幀球移進框仍不揮臂");
        model.update(press, new TeamInput());
        check(model.getHitCount(true) == 2 && model.ball.vx > 0,
                "第二次按鍵持續按住，下一幀球已進框即可攻擊");
    }

    private static void testBackRowAirSetIgnoresThreeMeterLine() throws Exception {
        double redLine = GameConfig.NET_X - GameConfig.THREE_METER_PX;
        double blueLine = GameConfig.NET_X + GameConfig.THREE_METER_PX;
        checkBackRowAirSetLegal(true, redLine);
        checkBackRowAirSetLegal(false, blueLine);
        checkBackRowAirSetLegal(true, Math.nextDown(redLine));
        checkBackRowAirSetLegal(false, Math.nextUp(blueLine));
    }

    private static void testWingAirSetMirrors() {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel model = new GameModel();
            model.getServeHandler().setRedServing(!redSide);
            model.getServeHandler().setWaitingForServe(false);
            Team team = redSide ? model.redTeam : model.blueTeam;
            model.recordRegularHit(redSide, team.setter);
            model.ball.x = GameConfig.NET_X;
            model.ball.y = 130;
            model.ball.vx = 0;
            model.ball.vy = 0;

            TeamInput approach = new TeamInput();
            approach.wingActionPressed = true;
            for (int frame = 0; frame < 50 && !team.wingSpiker.isAttackReady(); frame++) {
                updateOnlySide(model, redSide, approach);
            }
            check(team.wingSpiker.isAttackReady() && team.wingSpiker.jumping,
                    "紅藍 WS 都能進入空中攻擊準備狀態");
            updateOnlySide(model, redSide, new TeamInput());
            TeamInput modifier = new TeamInput();
            modifier.airSetModifier = true;
            updateOnlySide(model, redSide, modifier);
            model.ball.x = team.wingSpiker.attackHitBox.getCenterX();
            model.ball.y = team.wingSpiker.attackHitBox.getCenterY();
            model.ball.vx = 0;
            model.ball.vy = 0;
            TeamInput press = modifier.copy();
            press.wingActionPressed = true;
            updateOnlySide(model, redSide, press);
            check(team.wingSpiker.getAction() == PlayerAction.AIR_SETTING
                            && model.getHitCount(redSide) == 2
                            && model.didAirSetContactThisFrame()
                            && model.ball.vx == 0
                            && model.redScore == 0 && model.blueScore == 0,
                    "紅藍 WS 第二球空中舉球都由 Server 計次並送出可靠事件");
        }
    }

    private static void checkBackRowAirSetLegal(boolean redSide, double jumpStartCenterX) throws Exception {
        GameModel model = new GameModel();
        model.getServeHandler().setRedServing(!redSide);
        model.getServeHandler().setWaitingForServe(false);
        Team team = redSide ? model.redTeam : model.blueTeam;
        model.recordRegularHit(redSide, team.setter);
        model.ball.x = GameConfig.NET_X;
        model.ball.y = 130;
        model.ball.vx = 0;
        model.ball.vy = 0;
        team.backPlayer.x = jumpStartCenterX - team.backPlayer.imageWidth / 2.0;

        TeamInput jump = new TeamInput();
        jump.backJump = true;
        updateOnlySide(model, redSide, jump);
        check(team.backPlayer.jumping && team.backPlayer.isAttackReady(),
                "後排已起跳，準備空中舉球");
        team.backPlayer.jumpStartCenterX = jumpStartCenterX;
        updateOnlySide(model, redSide, new TeamInput());

        TeamInput modifier = new TeamInput();
        modifier.airSetModifier = true;
        modifier.backLeft = true;
        updateOnlySide(model, redSide, modifier);
        model.ball.x = team.backPlayer.attackHitBox.getCenterX();
        model.ball.y = team.backPlayer.attackHitBox.getCenterY();
        model.ball.vx = 0;
        model.ball.vy = 0;
        TeamInput press = modifier.copy();
        press.backJump = true;
        updateOnlySide(model, redSide, press);

        check(team.backPlayer.getAction() == PlayerAction.AIR_SETTING
                        && model.getHitCount(redSide) == 2 && model.ball.vx == 0
                        && model.didAirSetContactThisFrame(),
                "紅藍後排第二球均完成垂直空中舉球");
        check(model.redScore + model.blueScore == 0 && model.transientMessage == null,
                "後排空中舉球不論踩線與否均不判三米線違規");
        Packet.EventType eventType = Packet.EventType.AIR_SET_CONTACT;
        byte[] bytes = UdpCodec.event(7, 1, 1, eventType, 1,
                Packet.CompactState.from(model));
        UdpCodec.Event event = (UdpCodec.Event) UdpCodec.decode(bytes, bytes.length);
        GameModel client = new GameModel();
        event.state.applyToForClient(client);
        Team clientTeam = redSide ? client.redTeam : client.blueTeam;
        check(event.type == eventType
                        && client.getHitCount(redSide) == 2
                        && client.getLastHitter(redSide) == clientTeam.backPlayer
                        && clientTeam.backPlayer.getAction() == PlayerAction.AIR_SETTING
                        && clientTeam.backPlayer.jumpStartCenterX == jumpStartCenterX
                        && client.redScore == model.redScore
                        && client.blueScore == model.blueScore
                        && client.transientMessage == null,
                "紅藍空中舉球次數及角色狀態可由可靠事件同步");

        double highestY = model.ball.y;
        for (int frame = 0; frame < 80 && model.ball.vy < 0; frame++) {
            model.ball.update();
            highestY = Math.min(highestY, model.ball.y);
        }
        check(Math.abs(highestY - GameConfig.SETTER_SET_APEX_Y) < 1,
                "紅藍合法後排空中舉球共用同一最高點");

        double xAtSet = team.backPlayer.x;
        for (int frame = 0; frame < 120 && team.backPlayer.jumping; frame++) {
            team.backPlayer.update(new TeamInput());
        }
        check(!team.backPlayer.jumping
                        && (redSide ? team.backPlayer.x > xAtSet : team.backPlayer.x < xAtSet)
                        && team.backPlayer.getAction() == PlayerAction.IDLE
                        && team.backPlayer.assetName.equals(
                                redSide ? "player 1 back.png" : "player 2 back.png"),
                "紅藍後排空中舉球都沿本隊方向落地並恢復原圖");
    }

    private static void updateOnlySide(GameModel model, boolean redSide, TeamInput input) {
        model.update(redSide ? input : new TeamInput(), redSide ? new TeamInput() : input);
    }

    private static void testNetRoundedTopCollision() {
        NetHitBox net = new NetHitBox();
        Ball top = new Ball(net.getCenterX(), net.getTop() - GameConfig.BALL_RADIUS);
        top.vx = 0;
        top.vy = 5;
        check(top.collideWithNet(net) && top.vy < 0,
                "網子圓頂中心仍用原本反彈係數回彈");
        Ball corner = new Ball(net.getLeft() - GameConfig.BALL_RADIUS,
                net.getTop() - GameConfig.BALL_RADIUS);
        check(!net.intersectsBall(corner), "網子上方矩形直角已移除");
        check(Math.abs(net.getBottom() - GameConfig.FLOOR_Y) < 0.01,
                "網子底部仍貼地並維持直角");
    }

    private static void testAirSetAfterTakeoff() {
        for (int role : new int[]{0, 2}) {
            GameModel model = new GameModel();
            TeamInput attack = new TeamInput();
            Player player = prepareAttackReady(model, role, attack);
            attack.canBackAirSet = role == 0;
            attack.canWingAirSet = role == 2;
            attackerRelease(player, model.ball);

            TeamInput modifier = new TeamInput();
            modifier.ball = model.ball;
            modifier.airSetModifier = true;
            modifier.hasFirstRegularTouch = true;
            modifier.canBackAirSet = role == 0;
            modifier.canWingAirSet = role == 2;
            model.ball.x = -1000;
            model.ball.y = -1000;
            player.update(modifier);
            for (int frame = 0; frame < 5; frame++) {
                player.update(modifier);
            }
            check(player.getAction() == PlayerAction.ATTACK_READY,
                    "起跳後按住舉球組合鍵等待球，不提前舉球");

            TeamInput setPress = modifier.copy();
            setPress.backJump = role == 0;
            setPress.wingActionPressed = role == 2;
            player.update(setPress);
            check(player.getAction() == PlayerAction.ATTACK_READY
                            && !player.hasAirSetAttemptThisFrame(),
                    "球未進框時按攻擊鍵不播放舉球動畫，也不立即觸球");
            placeBallInAttackHitBox(model, player);
            player.update(setPress);
            check(player.getAction() == PlayerAction.AIR_SETTING,
                    "空中第二次攻擊鍵持續按住，球進框後切換舉球動畫");
            check(new RallyContactHandler(model).tryAirSetContact(model.redTeam, true),
                    "空中舉球於按鍵當幀完成碰球");
            check(model.getHitCount(true) == 2 && model.ball.vx == 0,
                    "空中舉球計第二球且垂直飛行");
            double highestY = model.ball.y;
            for (int frame = 0; frame < 80 && model.ball.vy < 0; frame++) {
                model.ball.update();
                highestY = Math.min(highestY, model.ball.y);
            }
            check(Math.abs(highestY - GameConfig.SETTER_SET_APEX_Y) < 1,
                    "空中舉球沿用舉球最高點");

            double xAtSet = player.x;
            if (role == 0) {
                player.update(new TeamInput());
                check(player.x > xAtSet && player.getAction() == PlayerAction.AIR_SETTING,
                        "等待 Server 狀態時，後排空中舉球仍沿原方向移動");
            }
            for (int frame = 0; frame < 120 && player.jumping; frame++) {
                player.update(new TeamInput());
            }
            check(!player.jumping, "空中舉球後角色會落地");
            if (role == 0) {
                check(player.x > xAtSet + 5,
                        "後排舉球後保持原本的空中橫向軌跡直到落地");
                check(player.getAction() == PlayerAction.IDLE
                                && player.assetName.equals("player 1 back.png"),
                        "後排落地立即恢復原本狀態與圖片");
                player.update(new TeamInput());
                check(player.getAction() == PlayerAction.IDLE,
                        "後排落地後不會卡在空中舉球動作");
            }
        }

        for (int role : new int[]{0, 2}) {
            GameModel preheld = new GameModel();
            TeamInput attack = new TeamInput();
            attack.airSetModifier = true;
            Player player = prepareAttackReady(preheld, role, attack);
            TeamInput release = attack.copy();
            release.backJump = false;
            release.wingActionPressed = false;
            player.update(release);
            TeamInput press = attack.copy();
            press.canBackAirSet = role == 0;
            press.canWingAirSet = role == 2;
            placeBallInAttackHitBox(preheld, player);
            player.update(press);
            check(player.getAction() == PlayerAction.AIR_SETTING
                            && player.hasAirSetAttemptThisFrame(),
                    "後排與 WS 起跳前預先按住舉球組合鍵，球進框後第二次按攻擊鍵可空中舉球");
            check(new RallyContactHandler(preheld).tryAirSetContact(preheld.redTeam, true)
                            && preheld.getHitCount(true) == 2 && preheld.ball.vx == 0,
                    "起跳前預按方向鍵的空中舉球也會於觸球當幀計第二球並垂直送出");
        }
    }

    private static void testWingDiveBeforeFirstReception() {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel model = new GameModel();
            Team team = redSide ? model.redTeam : model.blueTeam;
            TeamInput input = new TeamInput();
            input.wingActionPressed = true;
            team.wingSpiker.update(input);
            check(team.wingSpiker.getAction() == PlayerAction.DIVE
                            && team.wingSpiker.diving
                            && (redSide ? team.wingSpiker.vx > 0 : team.wingSpiker.vx < 0),
                    "紅藍 WS 第一球前只向網子撲球");
            check(team.wingSpiker.isDefaultHitBoxActive(),
                    "紅藍 WS 撲球期間一般碰撞框可接球");
        }
    }

    private static void testBlueControlsRetainNumpadMappings() {
        KeyboardController keyboard = new KeyboardController();
        JPanel source = new JPanel();
        for (int key : new int[]{KeyEvent.VK_NUMPAD0, KeyEvent.VK_NUMPAD4,
                KeyEvent.VK_NUMPAD5, KeyEvent.VK_NUMPAD6,
                KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT}) {
            keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                    key, KeyEvent.CHAR_UNDEFINED));
        }
        model.ControlInput blue = keyboard.getBlueInput();
        check(blue.backJump && blue.backDive && blue.servePressed
                        && blue.wingActionPressed && blue.setterJump && blue.mbActionPressed
                        && blue.airSetModifier,
                "測試數字列按鍵不會蓋掉藍隊 NumPad 操作與雙方向鍵空中舉球");
    }

    private static void testBlueDirectionMirrors() {
        KeyboardController keyboard = new KeyboardController();
        JPanel source = new JPanel();
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED));
        check(keyboard.getBlueInput().spikeFlat && keyboard.getBlueInput().backLeft
                        && keyboard.getBlueInput().serveType == model.serve.ServeType.NORMAL,
                "藍隊朝網的左鍵選平打，不再誤選短發球");
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                KeyEvent.VK_UP, KeyEvent.CHAR_UNDEFINED));
        check(keyboard.getBlueInput().spikeFlat && keyboard.getBlueInput().spikeLob,
                "藍隊上加左選長吊球");
        keyboard.keyReleased(new KeyEvent(source, KeyEvent.KEY_RELEASED, 0, 0,
                KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED));
        keyboard.keyReleased(new KeyEvent(source, KeyEvent.KEY_RELEASED, 0, 0,
                KeyEvent.VK_UP, KeyEvent.CHAR_UNDEFINED));
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                KeyEvent.VK_RIGHT, KeyEvent.CHAR_UNDEFINED));
        check(!keyboard.getBlueInput().spikeFlat
                        && keyboard.getBlueInput().serveType == model.serve.ServeType.SHORT,
                "藍隊遠網的右鍵只選短發球，不選平打");
    }

    private static void testBackJumpSpeedChosenAtTakeoff() {
        for (boolean redSide : new boolean[]{true, false}) {
            Team team = new Team(redSide);
            double line = GameConfig.NET_X + (redSide ? -1 : 1) * GameConfig.THREE_METER_PX;
            team.backPlayer.x = (redSide ? line + 20 : line - 20) - 50;
            TeamInput jump = new TeamInput();
            jump.backJump = true;
            team.backPlayer.update(jump);
            double chosen = team.backPlayer.vx;
            check(Math.abs(chosen) < 2.8 && Math.abs(chosen) > 0,
                    "靠網側起跳依攻擊框前緣降低橫速，左右對稱");
            for (int frame = 0; frame < 34; frame++) team.backPlayer.update(new TeamInput());
            check(Math.abs(team.backPlayer.vx - chosen) < 1e-9,
                    "後排起跳後橫速不因當下位置改變");
            double front = redSide
                    ? team.backPlayer.attackHitBox.getX() + team.backPlayer.attackHitBox.width
                    : team.backPlayer.attackHitBox.getX();
            check(Math.abs(front - (team.setter.x + team.setter.imageWidth / 2.0)) < 1e-6,
                    "靠網側起跳的攻擊框前緣在最高點對齊 Setter 圖片中心");
            Team behind = new Team(redSide);
            behind.backPlayer.x = (redSide ? line - 20 : line + 20) - 50;
            behind.backPlayer.update(jump);
            check(Math.abs(behind.backPlayer.vx) == 2.8,
                    "三米線後方仍以 2.8 為橫速上限");
        }
    }

    private static void testJumpServeFlow() {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel miss = jumpServeModel(redSide);
            TeamInput toss = jumpServeInput(true);
            updateOnlySide(miss, redSide, toss);
            check(miss.getServeHandler().getState() == ServeState.JUMP_TOSS,
                    "朝網方向加發球鍵先拋球，不算已發球");
            BackPlayer server = (redSide ? miss.redTeam : miss.blueTeam).backPlayer;
            double apexCenterX = server.x + server.imageWidth / 2.0
                    + (redSide ? 1 : -1) * 2.8 * 35;
            double attackBoxOffset = server.attackHitBox.getCenterX()
                    - (server.x + server.imageWidth / 2.0);
            double tossTargetX = server.plannedAttackHitBoxCenterAtApex();
            check(Math.abs(tossTargetX - (apexCenterX + attackBoxOffset)) < 1e-9
                            && Math.abs(attackBoxOffset) > 0,
                    "跳發拋球目標包含後排攻擊框相對圖片中心的偏移");
            Ball tossFlight = new Ball(miss.ball.x, miss.ball.y);
            tossFlight.vx = miss.ball.vx;
            tossFlight.vy = miss.ball.vy;
            for (int frame = 0; frame < 140
                    && tossFlight.y + tossFlight.radius < GameConfig.FLOOR_Y; frame++) {
                tossFlight.update();
            }
            check(Math.abs(tossFlight.x - tossTargetX) <= Math.abs(tossFlight.vx) + 1e-9,
                    "紅藍跳發拋球的預定落點對準起跳最高點攻擊框中心");
            double serverStartX = (redSide ? miss.redTeam : miss.blueTeam).backPlayer.x;
            TeamInput blockedMove = new TeamInput();
            blockedMove.backLeft = true;
            blockedMove.backRight = true;
            updateOnlySide(miss, redSide, blockedMove);
            check((redSide ? miss.redTeam : miss.blueTeam).backPlayer.x == serverStartX,
                    "跳發拋球後等待起跳期間不能用方向鍵移動後排");
            double highest = miss.ball.y;
            for (int frame = 0; frame < 140 && !miss.isRallyOverForNetwork(); frame++) {
                updateOnlySide(miss, redSide, new TeamInput());
                highest = Math.min(highest, miss.ball.y);
            }
            check(Math.abs(highest - GameConfig.SETTER_SET_APEX_Y) < 1
                            && miss.isRallyOverForNetwork()
                            && "發球犯規".equals(miss.transientMessage)
                            && (redSide ? miss.blueScore == 1 : miss.redScore == 1),
                    "拋球最高點與 Setter 相同；未擊球落地判發球方犯規");

            boolean hit = false;
            int successfulDelay = -1;
            for (int delay = 15; delay <= 45 && !hit; delay++) {
                GameModel model = jumpServeModel(redSide);
                updateOnlySide(model, redSide, jumpServeInput(true));
                for (int frame = 0; frame < delay; frame++) {
                    updateOnlySide(model, redSide, new TeamInput());
                }
                TeamInput press = jumpServeInput(false);
                updateOnlySide(model, redSide, press);
                check(model.getServeHandler().getState() == ServeState.JUMP_TOSS
                                && (redSide ? model.redTeam : model.blueTeam).backPlayer.jumping,
                        "第二次按發球鍵只讓後排起跳，不發球");
                updateOnlySide(model, redSide, new TeamInput());
                updateOnlySide(model, redSide, press);
                for (int frame = 0; frame < 65 && !model.isRallyOverForNetwork(); frame++) {
                    if (model.getServeHandler().getState() != ServeState.JUMP_TOSS) {
                        hit = true;
                        break;
                    }
                    updateOnlySide(model, redSide, press);
                }
                if (hit) {
                    successfulDelay = delay;
                    check(model.ball.vx == (redSide ? 1 : -1) * GameConfig.SERVE_JUMP_HORIZONTAL_SPEED
                                    && !model.isServeReceptionComplete(),
                            "第三次按住發球鍵，球進攻擊框後才由 Server 真正發球");
                    check(model.isAttackLocked(redSide), "跳發出手也鎖住同隊再次扣球");
                    Packet.CompactState.from(model).applyTo(new GameModel());
                }
            }
            check(hit, "紅藍跳發球拋球與後排起跳有可命中的時機");
            for (int route = 0; route < 4; route++) {
                checkJumpServeRoute(redSide, successfulDelay, route);
            }
            for (int delay = 0; delay <= 60; delay++) {
                for (int route = 0; route < 4; route++) {
                    checkJumpServeRouteIfHittable(redSide, delay, route);
                }
            }
        }
    }

    private static void testServePlayerCenters() {
        GameModel redServe = new GameModel();
        GameModel blueServe = new GameModel();
        blueServe.getServeHandler().setRedServing(false);
        blueServe.getServeHandler().setWaitingForServe(true);
        double redCenter = redServe.redTeam.backPlayer.x
                + redServe.redTeam.backPlayer.imageWidth / 2.0;
        double blueCenter = blueServe.blueTeam.backPlayer.x
                + blueServe.blueTeam.backPlayer.imageWidth / 2.0;
        check(redCenter == -10 && blueCenter == GameConfig.SCREEN_WIDTH + 10,
                "待發球後排圖片中心在紅 -10、藍 1210，左右鏡像");
        check(GameConfig.COURT_LEFT_X - redCenter == blueCenter - GameConfig.COURT_RIGHT_X,
                "兩隊後排圖片中心距離底線相同");
        check(redServe.ball.x == GameConfig.RED_SERVE_BALL_X
                        && blueServe.ball.x == GameConfig.BLUE_SERVE_BALL_X
                        && redServe.ball.x == GameConfig.BALL_RADIUS
                        && blueServe.ball.x == GameConfig.SCREEN_WIDTH - GameConfig.BALL_RADIUS,
                "發球員往場內移後，紅藍待發球球心仍停在原本位置");
    }

    private static void checkJumpServeRoute(boolean redSide, int delay, int route) {
        check(checkJumpServeRouteIfHittable(redSide, delay, route),
                "指定起跳時機可擊中跳發球");
    }

    private static boolean checkJumpServeRouteIfHittable(boolean redSide, int delay, int route) {
        GameModel model = jumpServeModel(redSide);
        updateOnlySide(model, redSide, jumpServeInput(true));
        for (int frame = 0; frame < delay; frame++) updateOnlySide(model, redSide, new TeamInput());
        updateOnlySide(model, redSide, jumpServeInput(false));
        updateOnlySide(model, redSide, new TeamInput());
        TeamInput hit = jumpServeInput(false);
        if (route == 1) hit.spikeShort = true;
        if (route == 2) {
            if (redSide) hit.backLeft = true;
            else hit.backRight = true;
        }
        if (route == 3) {
            if (redSide) hit.backRight = true;
            else hit.backLeft = true;
        }
        for (int frame = 0; frame < 65 && model.getServeHandler().getState() == ServeState.JUMP_TOSS; frame++) {
            updateOnlySide(model, redSide, hit.copy());
        }
        if (model.getServeHandler().getState() == ServeState.JUMP_TOSS) return false;
        double expectedVx = route == 2 ? GameConfig.SERVE_JUMP_SLOW_HORIZONTAL_SPEED
                : route == 1 ? GameConfig.SERVE_JUMP_SHORT_HORIZONTAL_SPEED : GameConfig.SERVE_JUMP_HORIZONTAL_SPEED;
        double expectedVy = route == 1 ? GameConfig.SERVE_JUMP_SHORT_VELOCITY_Y
                : route == 2 ? GameConfig.SERVE_JUMP_SLOW_VELOCITY_Y
                : route == 3 ? GameConfig.SERVE_JUMP_LONG_VELOCITY_Y : GameConfig.SERVE_JUMP_VELOCITY_Y;
        check(Math.abs(model.ball.vx) == expectedVx
                        && Math.abs(model.ball.vy - (expectedVy + GameConfig.GRAVITY)) < 1e-9,
                "跳發球路於命中時依方向鍵選擇水平或垂直初速: route=" + route
                        + " side=" + redSide + " vx=" + model.ball.vx + " vy=" + model.ball.vy);
        // 球路速度由玩家在 GameConfig 手動調整；此測試只檢查按鍵對應的出手速度，
        // 不把目前的調校值是否過網、界內當成固定玩法規則。
        if (route == 0) {
            double ownCourtX = redSide ? GameConfig.COURT_LEFT_X + 40
                    : GameConfig.COURT_RIGHT_X - 40;
            double opponentCourtX = redSide ? GameConfig.COURT_RIGHT_X - 40
                    : GameConfig.COURT_LEFT_X + 40;
            for (double landingX : new double[]{ownCourtX, opponentCourtX,
                    GameConfig.COURT_LEFT_X - 20, GameConfig.COURT_RIGHT_X + 20}) {
                GameModel landingModel = new GameModel();
                Packet.CompactState.from(model).applyTo(landingModel);
                landingModel.ball.x = landingX;
                landingModel.ball.y = GameConfig.FLOOR_Y - landingModel.ball.radius - 1;
                landingModel.ball.vx = 0;
                landingModel.ball.vy = 2;
                updateOnlySide(landingModel, redSide, new TeamInput());
                String expected = landingX == ownCourtX ? "發球犯規"
                        : landingX == opponentCourtX ? "IN" : "OUT";
                check(expected.equals(landingModel.transientMessage)
                                && (redSide ? landingModel.blueScore : landingModel.redScore)
                                        == (landingX == opponentCourtX ? 0 : 1),
                        "跳發擊出後依落點分類，不再將出界誤判成發球犯規: red="
                                + redSide + " x=" + landingX);
            }
        }
        return true;
    }

    private static GameModel jumpServeModel(boolean redSide) {
        GameModel model = new GameModel();
        model.getServeHandler().setRedServing(redSide);
        model.getServeHandler().setWaitingForServe(true);
        return model;
    }

    private static TeamInput jumpServeInput(boolean towardNet) {
        TeamInput input = new TeamInput();
        input.servePressed = true;
        input.backJump = true;
        input.backDive = true;
        input.spikeFlat = towardNet;
        return input;
    }

    private static void testAirSetRequiresBothDirectionKeys() {
        JPanel source = new JPanel();
        KeyboardController keyboard = new KeyboardController();
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                KeyEvent.VK_A, KeyEvent.CHAR_UNDEFINED));
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED));
        check(!keyboard.getRedInput().airSetModifier && !keyboard.getBlueInput().airSetModifier,
                "紅藍單按往左方向鍵不觸發空中舉球修正鍵");
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                KeyEvent.VK_D, KeyEvent.CHAR_UNDEFINED));
        keyboard.keyPressed(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0,
                KeyEvent.VK_RIGHT, KeyEvent.CHAR_UNDEFINED));
        check(keyboard.getRedInput().airSetModifier && keyboard.getBlueInput().airSetModifier,
                "紅隊 A+D、藍隊左+右同按才啟用空中舉球");
        keyboard.keyReleased(new KeyEvent(source, KeyEvent.KEY_RELEASED, 0, 0,
                KeyEvent.VK_A, KeyEvent.CHAR_UNDEFINED));
        keyboard.keyReleased(new KeyEvent(source, KeyEvent.KEY_RELEASED, 0, 0,
                KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED));
        check(!keyboard.getRedInput().airSetModifier && !keyboard.getBlueInput().airSetModifier,
                "放開任一方向鍵就取消空中舉球修正鍵");
    }

    private static void testBlockOnlyOnceAndSetterThirdTouch() {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel model = new GameModel();
            model.getServeHandler().setRedServing(!redSide);
            Team team = redSide ? model.redTeam : model.blueTeam;
            QuickAttacker blocker = team.quickAttacker;
            TeamInput block = new TeamInput();
            block.mbActionPressed = true;
            for (int frame = 0; frame < 15; frame++) blocker.update(block);
            model.ball.x = blocker.blockHitBox.getCenterX();
            model.ball.y = blocker.blockHitBox.getCenterY();
            double incomingVx = redSide ? -8 : 8;
            model.ball.vx = incomingVx;
            model.recordRegularHit(redSide, team.setter);
            RallyContactHandler contacts = new RallyContactHandler(model);
            contacts.collideTeam(team, redSide, block);
            check(model.hasBlocked(redSide) && model.getHitCount(redSide) == 1,
                    "紅藍首次攔網反彈但不計次");
            model.ball.x = blocker.blockHitBox.getCenterX();
            model.ball.y = blocker.blockHitBox.getCenterY();
            model.ball.vx = incomingVx;
            contacts.collideTeam(team, redSide, block);
            check(model.ball.vx == incomingVx && model.getHitCount(redSide) == 1,
                    "紅藍同隊第二次碰到攔網框直接穿過");
            model.resetTeamContacts(redSide);
            check(model.hasBlocked(redSide), "單純重算觸球次數不能重新開放攔網框");
            model.recordRegularHit(redSide, team.setter);

            model.recordRegularHit(redSide, team.backPlayer);
            model.ball.x = team.setter.hitBox.getCenterX();
            model.ball.y = team.setter.hitBox.getCenterY();
            contacts.collideTeam(team, redSide, new TeamInput());
            check(model.getHitCount(redSide) == 3 && model.getLastHitter(redSide) == team.setter,
                    "紅藍 Setter 接第一球後可再接第三球");
        }
    }

    private static void attackerRelease(Player player, model.ball.Ball ball) {
        TeamInput release = new TeamInput();
        release.ball = ball;
        release.hasFirstRegularTouch = true;
        player.update(release);
    }

    private static Player prepareAttackReady(GameModel model, int role, TeamInput pressed) {
        model.recordRegularHit(false, model.blueTeam.backPlayer);
        model.recordRegularHit(true, model.redTeam.setter);
        pressed.hasFirstRegularTouch = true;
        pressed.ball = model.ball;
        Player attacker;
        if (role == 0) {
            attacker = model.redTeam.backPlayer;
            pressed.backJump = true;
        } else if (role == 1) {
            attacker = model.redTeam.quickAttacker;
            pressed.mbActionPressed = true;
        } else {
            attacker = model.redTeam.wingSpiker;
            pressed.wingActionPressed = true;
        }
        for (int frame = 0; frame < 80 && attacker.getAction() != PlayerAction.ATTACK_READY; frame++) {
            attacker.update(pressed);
        }
        check(attacker.getAction() == PlayerAction.ATTACK_READY, "攻擊者完成助跑或起跳");
        for (Player other : model.redTeam.getPlayers()) {
            if (other != attacker) other.x = -500;
        }
        return attacker;
    }

    private static void placeBallInAttackHitBox(GameModel model, Player attacker) {
        model.ball.x = attacker.attackHitBox.getCenterX();
        model.ball.y = attacker.attackHitBox.getCenterY();
    }

    private static void testClientPredictionDoesNotResolveCollisions() {
        GameModel client = new GameModel();
        client.getServeHandler().setWaitingForServe(false);
        placeBallApproachingNet(client);
        double ballX = client.ball.x;
        client.updateForNetworkPrediction(new TeamInput(), true);
        check(client.ball.x == ballX && client.ball.vx == 8 && !client.didBallHitNetThisFrame(),
                "Client 不模擬撞網，也不改變權威球位置或速度");

        client.ball.x = client.redTeam.setter.hitBox.getCenterX();
        client.ball.y = client.redTeam.setter.hitBox.getCenterY();
        client.updateForNetworkPrediction(new TeamInput(), true);
        check(client.getHitCount(true) == 0 && client.ball.vx == 8,
                "Client 不自行判定球員觸球");

        client.ball.y = GameConfig.FLOOR_Y - client.ball.radius + 1;
        client.updateForNetworkPrediction(new TeamInput(), true);
        TeamInput action = new TeamInput();
        action.mbActionPressed = true;
        client.updateForNetworkPrediction(action, true);
        check(client.redScore == 0 && client.blueScore == 0
                        && !client.isRallyOverForNetwork()
                        && client.redTeam.quickAttacker.getAction() == PlayerAction.BLOCK,
                "Client 預測到落地也不能停止本機操作或自行結束回合");
    }

    private static void testNetworkServeKeyMustBeReleasedBeforeDive() {
        GameModel server = new GameModel();
        TeamInput heldServe = new TeamInput();
        heldServe.servePressed = true;
        heldServe.backJump = true;
        heldServe.backDive = true;
        server.update(heldServe.copy(), new TeamInput());
        check(server.getServeHandler().getState() == ServeState.IN_PLAY,
                "Server 可在發球同幀直接進入 IN_PLAY");

        GameModel client = new GameModel();
        Packet.CompactState.from(server).applyToForClient(client);
        client.getServeHandler().lockNetworkPostServeBackAction();
        for (int frame = 0; frame < 5; frame++) {
            if (frame == 2) {
                Packet.CompactState.from(server).applyToForClient(client);
            }
            client.updateForNetworkPrediction(heldServe, true);
        }
        check(client.redTeam.backPlayer.getAction() != PlayerAction.DIVE,
                "Client 收到 IN_PLAY 的 SERVE 事件後，按住原發球鍵不會撲球");

        client.updateForNetworkPrediction(new TeamInput(), true);
        check(client.redTeam.backPlayer.getAction() != PlayerAction.DIVE,
                "放開發球鍵的當幀也不會撲球");
        client.updateForNetworkPrediction(heldServe, true);
        check(client.redTeam.backPlayer.getAction() == PlayerAction.DIVE,
                "發球鍵放開後重新按下，才允許後排撲球");
    }

    private static void testScorePhasesAndReleaseGate() throws Exception {
        GameModel model = new GameModel();
        double initialSetterX = new Team(true).setter.x;
        double initialQuickX = new Team(true).quickAttacker.x;
        double initialWingX = new Team(true).wingSpiker.x;
        model.awardPointWithMessage(true, "IN");
        model.redTeam.setter.x += 20;
        model.redTeam.quickAttacker.x += 20;
        model.redTeam.wingSpiker.x += 20;
        model.spikeEffect.startSpikeTrail(true);
        model.spikeEffect.addTrailPoint(1, 2);
        model.spikeEffect.spawnSmoke(3, 4);

        TeamInput dive = new TeamInput();
        dive.backJump = true;
        dive.backDive = true;
        model.update(dive, new TeamInput());
        check(model.redTeam.backPlayer.diving && !model.redTeam.backPlayer.jumping,
                "第一球未接起時死球階段的後排動作是撲球");

        for (int frame = 1; frame < 59; frame++) model.update(new TeamInput(), new TeamInput());
        check(!model.isLockedScorePhase(), "第 59 幀仍可操作");
        model.update(new TeamInput(), new TeamInput());
        check(model.isLockedScorePhase(), "第 60 幀結束後進入 30 幀鎖定");
        check(model.redTeam.backPlayer.x == GameConfig.RED_BACK_SERVE_X
                        && model.redTeam.backPlayer.y == GameConfig.RED_BACK_SERVE_Y,
                "階段切換時下一球發球後排直接站到發球位");
        check(model.blueTeam.backPlayer.x == new Team(false).backPlayer.x,
                "接發方後排照常歸位");
        check(model.redTeam.setter.x == initialSetterX
                        && model.redTeam.quickAttacker.x == initialQuickX
                        && model.redTeam.wingSpiker.x == initialWingX,
                "階段切換時其他球員也歸位");
        check(!model.redTeam.backPlayer.diving, "階段切換時取消舊動作");
        check(model.spikeEffect.getTrailPoints().isEmpty()
                        && model.spikeEffect.getSmokeParticles().isEmpty()
                        && !model.spikeEffect.isSpikeTrailActive(),
                "鎖定階段清除軌跡與煙霧");
        check(model.transientMessageTimer == 30, "得分原因剩餘 30 幀");
        double hiddenBallX = model.ball.x;
        double hiddenBallY = model.ball.y;

        byte[] snapshot = UdpCodec.welcome(1, 2, true, 3, Packet.CompactState.from(model));
        GameModel copy = new GameModel();
        ((UdpCodec.Welcome) UdpCodec.decode(snapshot, snapshot.length)).state.applyTo(copy);
        check(copy.isLockedScorePhase()
                        && copy.redTeam.backPlayer.x == GameConfig.RED_BACK_SERVE_X,
                "網路快照同步歸位與鎖定階段");

        GameModel networkModel = new GameModel();
        GameModel serverModel = new GameModel();
        serverModel.awardPointWithMessage(true, "IN");
        Packet.CompactState.from(serverModel).applyTo(networkModel);
        TeamInput networkAction = new TeamInput();
        networkAction.mbActionPressed = true;
        networkModel.updateForNetworkPrediction(networkAction, true);
        check(networkModel.redTeam.quickAttacker.getAction() == PlayerAction.BLOCK,
                "網路 Client 在得分後前 60 幀仍能操作角色");
        Packet.CompactState.from(model).applyTo(networkModel);
        networkModel.updateForNetworkPrediction(networkAction, true);
        check(networkModel.redTeam.quickAttacker.getAction() == PlayerAction.IDLE,
                "網路 Client 在後 30 幀禁止新動作");

        for (int frame = 0; frame < 29; frame++) {
            TeamInput held = new TeamInput();
            held.backLeft = true;
            held.servePressed = true;
            held.mbActionPressed = true;
            model.update(held, new TeamInput());
        }
        check(model.isLockedScorePhase()
                        && model.redTeam.backPlayer.x == GameConfig.RED_BACK_SERVE_X,
                "30 幀期間不能移動或觸發動作");
        check(model.ball.x == hiddenBallX && model.ball.y == hiddenBallY,
                "30 幀期間球不更新");
        TeamInput held = new TeamInput();
        held.servePressed = true;
        held.mbActionPressed = true;
        model.update(held, new TeamInput());
        check(model.getServeHandler().getState() == ServeState.WAITING_FOR_SERVE,
                "90 幀結束才進入等待發球");
        check(model.transientMessage == null, "得分原因在第 90 幀結束");

        held = new TeamInput();
        held.servePressed = true;
        held.mbActionPressed = true;
        model.update(held, new TeamInput());
        check(model.getServeHandler().getState() == ServeState.WAITING_FOR_SERVE,
                "鎖定期持續按住的發球鍵不自動發球");
        check(model.redTeam.quickAttacker.getAction() == PlayerAction.IDLE,
                "鎖定期持續按住的角色鍵不自動觸發");

        model.update(new TeamInput(), new TeamInput());
        TeamInput freshPress = new TeamInput();
        freshPress.servePressed = true;
        freshPress.mbActionPressed = true;
        model.update(freshPress, new TeamInput());
        check(model.getServeHandler().getState() != ServeState.WAITING_FOR_SERVE,
                "放開後重新按下才發球");
        check(model.redTeam.quickAttacker.getAction() == PlayerAction.BLOCK,
                "放開後重新按下才觸發 MB 動作");

        GameModel blueServing = new GameModel();
        blueServing.awardPointWithMessage(false, "OUT");
        for (int frame = 0; frame < 60; frame++) {
            blueServing.update(new TeamInput(), new TeamInput());
        }
        check(blueServing.blueTeam.backPlayer.x == GameConfig.BLUE_BACK_SERVE_X
                        && blueServing.blueTeam.backPlayer.y == GameConfig.BLUE_BACK_SERVE_Y,
                "藍隊取得發球權時也直接站到發球位");
    }

    private static void testFormalScoringBothSides() {
        GameModel model = new GameModel();
        check(model.getServeHandler().isRedServing(), "正式對局第一球由紅方發球");
        for (boolean redWins : new boolean[]{false, true}) {
            model.awardPointWithMessage(redWins, "IN");
            check(model.getServeHandler().isRedServing() == redWins
                    && (redWins ? model.redScore : model.blueScore) == 1
                    && model.transientMessageTimer == 90, "得分、發球權及判決共用正式比賽流程");
            for (int frame = 0; frame < 60; frame++) model.update(new TeamInput(), new TeamInput());
            check(model.isLockedScorePhase(), "前 60 幀後歸位鎖定");
            for (int frame = 0; frame < 30; frame++) model.update(new TeamInput(), new TeamInput());
            check(model.getServeHandler().isWaitingForServe() && model.transientMessage == null,
                    "後 30 幀結束才允許下一球");
        }
        model.restart();
        check(model.redScore == 0 && model.blueScore == 0 && model.getServeHandler().isRedServing(),
                "正式模式重開清分並由紅方發球");
    }

    private static void testFinalPointStopsBeforeNextServe() {
        GameModel model = new GameModel();
        TeamInput serve = new TeamInput();
        serve.servePressed = true;
        model.update(serve, new TeamInput());
        model.redScore = 24;
        model.blueScore = 23;
        model.awardPointWithMessage(true, "IN");
        ServeState stateAtFinalPoint = model.getServeHandler().getState();
        double ballX = model.ball.x;
        model.spikeEffect.startSpikeTrail(true);
        model.spikeEffect.addTrailPoint(ballX, model.ball.y);
        model.spikeEffect.spawnSmoke(ballX, model.ball.y);
        int initialSmokeFrames = model.spikeEffect.getSmokeParticles().get(0).remainingFrames;
        TeamInput redAction = new TeamInput();
        redAction.mbActionPressed = true;
        TeamInput blueAction = new TeamInput();
        blueAction.mbActionPressed = true;
        model.update(redAction, blueAction);
        check(model.redTeam.quickAttacker.getAction() == PlayerAction.BLOCK
                        && model.blueTeam.quickAttacker.getAction() == PlayerAction.BLOCK,
                "賽末結果顯示後雙方仍可操作球員");
        check(model.ball.x != ballX
                        && !model.spikeEffect.getTrailPoints().isEmpty()
                        && model.spikeEffect.getSmokeParticles().get(0).remainingFrames < initialSmokeFrames,
                "賽末結果顯示後球、軌跡與煙霧仍持續更新");
        for (int frame = 0; frame < 100; frame++) model.update(new TeamInput(), new TeamInput());
        check(model.matchOver && model.getServeHandler().getState() == stateAtFinalPoint,
                "賽末得分立即顯示結果，且永不準備下一次發球");
        check(model.redScore == 25 && model.blueScore == 23,
                "賽末繼續動畫時不再判定碰撞或得分");

        GameModel networkCopy = new GameModel();
        Packet.CompactState.from(model).applyTo(networkCopy);
        double networkBallX = networkCopy.ball.x;
        networkCopy.updateForNetworkPrediction(new TeamInput(), true);
        check(networkCopy.matchOver && networkCopy.ball.x == networkBallX,
                "網路 Client 賽末只延續本機操作，不自行推進權威球");

        model.restart();
        check(!model.matchOver && model.redScore == 0
                        && model.getServeHandler().getState() == ServeState.WAITING_FOR_SERVE,
                "按 R 重新開始後恢復等待發球");
    }

    private static void testBackRunAcceleration() {
        for (boolean redSide : new boolean[]{true, false}) {
            BackPlayer back = new Team(redSide).backPlayer;
            TeamInput run = new TeamInput();
            run.backRight = redSide;
            run.backLeft = !redSide;
            double[] stageSpeeds = {GameConfig.BACK_RUN_START_SPEED, GameConfig.BACK_RUN_SECOND_STAGE_SPEED,
                    GameConfig.BACK_RUN_THIRD_STAGE_SPEED, GameConfig.BACK_RUN_FOURTH_STAGE_SPEED};
            double[] stageDurationsSeconds = {.1, .2, .2, .2};
            for (int stage = 0; stage < stageSpeeds.length; stage++) {
                double speed = stageSpeeds[stage];
                int durationFrames = (int) Math.round(GameConfig.TICKS_PER_SECOND * stageDurationsSeconds[stage]);
                for (int tick = 0; tick < durationFrames; tick++) {
                    double previousX = back.x;
                    back.update(run);
                    check(Math.abs(back.vx) == speed
                                    && Math.abs((back.x - previousX) - (redSide ? speed : -speed)) < 1e-9,
                            "左右後排在指定時間升階，實際位移使用該階段速度");
                }
            }
            back.update(run);
            check(Math.abs(back.vx) == GameConfig.BACK_RUN_MAX_SPEED, "0.7 秒後使用最高階段速度");
            run.backLeft = !run.backLeft;
            run.backRight = !run.backRight;
            back.update(run);
            check(Math.abs(back.vx) == GameConfig.BACK_RUN_START_SPEED, "換方向重新累計加速時間");
            back.update(new TeamInput());
            back.update(run);
            check(Math.abs(back.vx) == GameConfig.BACK_RUN_START_SPEED, "放開再按從第一階開始");
            run.backLeft = true;
            run.backRight = true;
            back.update(run);
            check(back.vx == 0 && back.getAction() == PlayerAction.IDLE,
                    "雙方向鍵同按取消加速並顯示站立");
            back.resetToInitial();
            run.backLeft = !redSide;
            run.backRight = redSide;
            back.update(run);
            check(Math.abs(back.vx) == GameConfig.BACK_RUN_START_SPEED, "新一球不沿用加速時間");
        }
    }

    private static void testBlockTouchHintLifetimeAndRendering() {
        GameModel model = new GameModel();
        for (boolean redSide : new boolean[]{true, false}) model.blockTouchEffect.show(redSide);
        var frame = view.RenderFrame.capture(model, null);
        check(frame.players().stream().filter(view.RenderFrame.PlayerImage::showBlockTouch).count() == 2,
                "只有兩側 MB 顯示攔網提示");
        view.PlayerRenderer renderer = new view.PlayerRenderer(new view.AssetLoader());
        for (boolean mirror : new boolean[]{false, true}) {
          for (var player : frame.players()) {
            if (!player.showBlockTouch()) continue;
            BufferedImage image = new BufferedImage(1200, 675, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            renderer.drawBlockTouch(g, player, mirror);
            g.dispose();
            int pixels = 0, left = 1200, right = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    Color pixel = new Color(image.getRGB(x, y), true);
                    if (pixel.getAlpha() == 0) continue;
                    pixels++;
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    check((pixel.getRed() > pixel.getBlue()) == player.redSide(), "提示維持隊伍顏色");
                    check(y < player.y(), "提示位於 MB 正上方");
                }
            }
            double center = mirror ? 1200 - player.x() - player.width() / 2.0 : player.x() + player.width() / 2.0;
            check(pixels > 0 && Math.abs((left + right) / 2.0 - center) < 5, "一般與鏡像視角的提示均水平置中");
          }
        }
        for (int i = 1; i < BlockTouchEffect.DURATION_FRAMES; i++) model.blockTouchEffect.beginFrame();
        check(model.blockTouchEffect.isVisible(true) && model.blockTouchEffect.isVisible(false), "提示維持完整設定時間");
        model.blockTouchEffect.beginFrame();
        check(!model.blockTouchEffect.isVisible(true) && !model.blockTouchEffect.isVisible(false), "提示到期消失");
        model.blockTouchEffect.show(true);
        model.restart();
        check(!model.blockTouchEffect.isVisible(true), "整場重開清除舊攔網提示");
    }

    private static void testHandBlockDebugFrame() {
        var game = new GameModel();
        var jump = new TeamInput();
        jump.mbActionPressed = true;
        for (var team : new Team[]{game.redTeam, game.blueTeam}) {
            for (int t = 0; t < 20; t++) team.quickAttacker.update(jump);
        }
        var frame = view.RenderFrame.capture(game, null);
        var renderer = new view.PlayerRenderer(new view.AssetLoader());
        boolean original = view.DebugSettings.areHitBoxesVisible();
        try {
            for (var team : new Team[]{game.redTeam, game.blueTeam}) {
                var player = frame.players().stream().filter(p -> p.redSide() == team.redSide && p.block() != null)
                        .findFirst().orElseThrow();
                var box = team.quickAttacker.blockHitBox;
                var hand = player.block();
                box.rotationDegrees += 10;
                check(hand.surface().rotationDegrees() != box.surface().rotationDegrees(),
                        "已擷取的曲面不跟著下一幀角度改變");
                var canvas = new BufferedImage(GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT,
                        BufferedImage.TYPE_INT_ARGB);
                var tip = hand.surface().spine().getFirst();
                int x = (int) Math.round(hand.centerX() + (team.redSide ? tip.x() : -tip.x()));
                int y = (int) Math.round(hand.centerY() + tip.y());
                Graphics2D g = canvas.createGraphics();
                try {
                    view.DebugSettings.setHitBoxesVisible(false);
                    renderer.draw(g, player);
                    int before = canvas.getRGB(x, y);
                    canvas.setRGB(x, y, 0);
                    view.DebugSettings.setHitBoxesVisible(true);
                    renderer.draw(g, player);
                    check(before != canvas.getRGB(x, y), "F3 在兩側實際指尖位置顯示曲面");
                } finally {
                    g.dispose();
                }
            }
        } finally {
            view.DebugSettings.setHitBoxesVisible(original);
        }
    }

    private static void testHandBlockMinimumSpeed() {
        for (boolean redSide : new boolean[]{true, false}) {
            for (double speed : new double[]{0, .2, 20}) {
                var game = new GameModel();
                game.getServeHandler().setWaitingForServe(false);
                var team = redSide ? game.redTeam : game.blueTeam;
                var opponent = redSide ? game.blueTeam : game.redTeam;
                game.recordRegularHit(!redSide, opponent.backPlayer);
                var input = new TeamInput(); input.mbActionPressed = true;
                for (int t = 0; t < 15; t++) team.quickAttacker.update(input);
                var box = team.quickAttacker.blockHitBox;
                check(team.quickAttacker.isBlockHitBoxActive(), "實際手部攔網期間測試");
                game.ball.x = box.getCenterX() + (redSide ? 3 : -3);
                game.ball.y = box.getCenterY();
                game.ball.vx = (redSide ? -1 : 1) * speed; game.ball.vy = 0;
                new RallyContactHandler(game).collideTeam(team, redSide, input);
                check(game.hasBlocked(redSide), "手框碰撞必須實際發生");
                check(Math.abs(Math.hypot(game.ball.vx, game.ball.vy)
                                - Math.max(speed * GameConfig.BLOCK_HITBOX_BOUNCE, GameConfig.BLOCK_HITBOX_MIN_REBOUND_SPEED)) < .00001,
                        "正式碰撞使用可調手部下限，高速球保留係數");
            }
        }
    }

    private static void testMbHeadBlockAndTouchOut() {
        Team red = new Team(true);
        Team blue = new Team(false);
        checkMirroredHitBox(red.quickAttacker.headBlockHitBox, blue.quickAttacker.headBlockHitBox, "MB 頭部圓框");
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel model = new GameModel();
            model.getServeHandler().setWaitingForServe(false);
            model.recordRegularHit(false, model.blueTeam.backPlayer);
            Team team = redSide ? model.redTeam : model.blueTeam;
            Team opponent = redSide ? model.blueTeam : model.redTeam;
            model.recordHit(!redSide, opponent.wingSpiker);
            QuickAttacker mb = team.quickAttacker;
            TeamInput ready = new TeamInput();
            ready.hasFirstRegularTouch = true;
            mb.update(ready);
            check(mb.assetName.endsWith("MB ready attack.png"), "MB 地面待攻圖片依第一球切換");
            TeamInput block = new TeamInput();
            block.mbActionPressed = true;
            mb.update(block);
            check(mb.isHeadBlockHitBoxActive() && !mb.isBlockHitBoxActive(), "block1 僅啟用頭部圓框");
            model.ball.x = mb.headBlockHitBox.getCenterX() + (redSide ? 5 : -5);
            model.ball.y = mb.headBlockHitBox.getCenterY();
            model.ball.vx = redSide ? -2 : 2;
            model.ball.vy = 0;
            model.spikeEffect.startSpikeTrail(!redSide);
            model.spikeEffect.addTrailPoint(model.ball.x, model.ball.y);
            new RallyContactHandler(model).collideTeam(team, redSide, block);
            check(Math.abs(Math.hypot(model.ball.vx, model.ball.vy) - 1.4) < 1e-9,
                    "頭部反彈係數為 0.7，低速球不被強制加速");
            check(model.hasBlocked(redSide) && model.getHitCount(redSide) == 0
                            && model.spikeEffect.isSpikeTrailActive() && !model.spikeEffect.getTrailPoints().isEmpty()
                            && model.blockTouchEffect.isVisible(redSide),
                    "圓框不計一般觸球，保留軌跡並顯示攔網提示");
            for (int i = 0; i < 14; i++) mb.update(block);
            check(mb.isBlockHitBoxActive() && !mb.isHeadBlockHitBoxActive(), "block2 改用原攔網框");
            model.ball.x = mb.blockHitBox.getCenterX();
            model.ball.y = mb.blockHitBox.getCenterY();
            model.ball.vx = 2;
            new RallyContactHandler(model).collideTeam(team, redSide, block);
            check(model.ball.vx == 2, "頭部圓框與手部攔網框共用一次碰撞限制");
            for (int i = 0; i < 30; i++) mb.update(block);
            check(mb.isHeadBlockHitBoxActive(), "縮手後到落地前再次顯示頭部圓框");
            model.ball.x = 0;
            model.ball.y = GameConfig.FLOOR_Y - model.ball.radius;
            model.ball.vx = 0;
            model.ball.vy = 0;
            model.update(new TeamInput(), new TeamInput());
            check("TOUCH OUT".equals(model.transientMessage), "攔網後依實際出界顯示 TOUCH OUT");
            check(!model.spikeEffect.getSmokeParticles().isEmpty(), "攔網後保留軌跡，落地仍產生煙霧");
        }
    }

    private static void testWingReturnCanReceive() {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel model = new GameModel();
            model.getServeHandler().setWaitingForServe(false);
            model.recordRegularHit(false, model.blueTeam.backPlayer);
            Team team = redSide ? model.redTeam : model.blueTeam;
            WingSpiker ws = team.wingSpiker;
            double home = ws.x;
            ws.x += redSide ? 60 : -60;
            ws.applyNetworkAction(PlayerAction.RUN_RETURN, ws.assetName, 0);
            ws.update(new TeamInput());
            check(ws.isDefaultHitBoxActive(), "WS 返回中可接一般球");
            for (Player player : team.getPlayers()) if (player != ws) player.x = -500;
            model.ball.x = ws.hitBox.getCenterX();
            model.ball.y = ws.hitBox.getCenterY();
            new RallyContactHandler(model).collideTeam(team, redSide, new TeamInput());
            check(ws.getAction() == PlayerAction.RECEIVING, "返回接球後播放接球圖片");
            double pausedX = ws.x;
            for (int i = 0; i < 30; i++) ws.update(new TeamInput());
            check(ws.x == pausedX && ws.getAction() == PlayerAction.RUN_RETURN,
                    "接球動畫停留 30 幀後恢復返回");
            for (int i = 0; i < 20; i++) ws.update(new TeamInput());
            check(ws.x == home && ws.getAction() == PlayerAction.IDLE, "接完球仍返回原位置");
        }
    }

    private static void testAttackLockAndPossession() {
        KeyboardController keyboard = new KeyboardController();
        for (int key : new int[]{KeyEvent.VK_NUMPAD6, KeyEvent.VK_9, KeyEvent.VK_NUMPAD4, KeyEvent.VK_7}) {
            KeyEvent press = new KeyEvent(new JPanel(), KeyEvent.KEY_PRESSED, 0, 0, key, KeyEvent.CHAR_UNDEFINED);
            keyboard.keyPressed(press);
            model.ControlInput input = keyboard.getBlueInput();
            boolean mbKey = key == KeyEvent.VK_NUMPAD6 || key == KeyEvent.VK_9;
            check(input.mbActionPressed == mbKey && input.wingActionPressed != mbKey, "右方 MB／WS 兩套按鍵均已交換");
            keyboard.keyReleased(new KeyEvent(new JPanel(), KeyEvent.KEY_RELEASED, 0, 0, key, KeyEvent.CHAR_UNDEFINED));
        }
        GameModel model = new GameModel();
        model.getServeHandler().setWaitingForServe(false);
        model.recordRegularHit(false, model.blueTeam.backPlayer);
        for (Player player : model.redTeam.getPlayers()) {
            model.lockAttack(true);
            player.jumping = true;
            player.startAttackSwingAnimation();
            model.ball.x = player.attackHitBox.getCenterX();
            model.ball.y = player.attackHitBox.getCenterY();
            model.ball.vx = 0;
            player.captureAttackAttemptBallOverlap(model.ball);
            new RallyContactHandler(model).collideTeam(model.redTeam, true, new TeamInput());
            check(model.ball.vx == 0, "扣球鎖定阻止同隊所有角色再次扣球");
        }
        model.recordBlock(false, model.blueTeam.quickAttacker);
        check(model.isAttackLocked(true), "攔網不解除扣球鎖定");
        model.recordRegularHit(true, model.redTeam.setter);
        check(!model.isAttackLocked(true) && !model.isAttackLocked(false), "一般接球解除兩隊扣球鎖定");
        check(!model.pendingTouchOut, "一般接球清除 TOUCH OUT 標記");
        model.recordRegularHit(false, model.blueTeam.setter);
        check(model.getHitCount(true) == 0 && model.getHitCount(false) == 1,
                "球權交替清除前一隊的觸球次數，避免雙方 MB 同為待攻");
    }

    private static void testNetAppearanceAndFlash() {
        GameModel model = new GameModel();
        model.getServeHandler().setWaitingForServe(false);
        placeBallApproachingNet(model);
        model.update(new TeamInput(), new TeamInput());
        check(model.netFlashFrames == GameConfig.NET_FLASH_FRAMES && model.netHitBox.getRight() - model.netHitBox.getLeft() == 4,
                "碰網觸發設定的閃爍時間，實際網寬仍為 4");
        BufferedImage normal = new BufferedImage(1200, 675, BufferedImage.TYPE_INT_RGB);
        BufferedImage flash = new BufferedImage(1200, 675, BufferedImage.TYPE_INT_RGB);
        Graphics2D a = normal.createGraphics();
        Graphics2D b = flash.createGraphics();
        new CourtRenderer().draw(a, false, 0);
        new CourtRenderer().draw(b, false, GameConfig.NET_FLASH_FRAMES);
        a.dispose();
        b.dispose();
        int top = (int) (GameConfig.FLOOR_Y - GameConfig.NET_HEIGHT);
        check(normal.getRGB(600, top + 50) != flash.getRGB(600, top + 50)
                        && normal.getRGB(600, top + 110) == flash.getRGB(600, top + 110),
                "只有上方 100 像素灰網閃爍，深紅球柱不閃");
        model.redScore = 24;
        model.blueScore = 0;
        model.awardPointWithMessage(true, "IN");
        check(model.matchOver && model.transientMessageTimer == 90, "賽末先顯示 90 幀判決");
        for (int i = 0; i < 89; i++) model.update(new TeamInput(), new TeamInput());
        check(model.transientMessageTimer == 1, "第 89 幀仍顯示判決");
        model.update(new TeamInput(), new TeamInput());
        check(model.transientMessageTimer == 0 && model.matchOver, "第 90 幀後保留勝負結果");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
