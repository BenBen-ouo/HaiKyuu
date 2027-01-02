import java.util.Random;
import model.ControlInput;
import model.GameConfig;
import model.GameModel;
import model.TeamInput;
import model.ai.AiDifficulty;
import model.ai.AiObservation;
import model.ai.RuleBasedAi;
import model.player.PlayerAction;
import model.rally.ContactEvent;

/** 正常來回第一球的真實起跳、攻擊、鎖定與左右／預測／快照行為。 */
public final class MbFirstBallAttackTest {
    public static void main(String[] args) {
        testManualAndInputRelease();
        testQuickSetPriority();
        testUntouchedQuickSet();
        testDelayedJumpAndRelease();
        testWingAndBackPriority();
        testEarlyJumpAndContactBoundary();
        testBlockPriority();
        testUnreachableAndServe();
        testNetworkPrediction();
        testAiFirstAttack();
        testAiEarlyJumpAndLaterShot();
        testAiDefendsSpike();
        testCopyAndReset();
        System.out.println("MbFirstBallAttackTest passed");
    }
    private static GameModel incoming(boolean red, boolean normalRally, double x, double y) {
        var game = new GameModel();
        game.getServeHandler().setRedServing(!red);
        game.getServeHandler().setWaitingForServe(true);
        game.getServeHandler().setWaitingForServe(false);
        if (normalRally) {
            var own = red ? game.redTeam : game.blueTeam;
            var opponent = red ? game.blueTeam : game.redTeam;
            game.recordRegularHit(red, own.backPlayer);
            game.recordRegularHit(!red, opponent.backPlayer);
        }
        game.ball.x = red ? x : GameConfig.SCREEN_WIDTH - x;
        game.ball.y = y; game.ball.vx = game.ball.vy = 0;
        game.ball.syncPreviousPosition();
        return game;
    }
    private static void step(GameModel game, boolean red, boolean pressed) {
        var input = new ControlInput(); input.mbActionPressed = pressed;
        game.update(red ? input : new ControlInput(), red ? new ControlInput() : input);
    }
    private static void testManualAndInputRelease() {
        for (boolean red : new boolean[]{true, false}) {
            var game = incoming(red, true, 590, 300);
            var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
            check(game.canMbAttackFirstBall(red) && game.getHitCount(red) == 0, "第一球尚未接起且不是接發球");
            int contact = mb.firstBallAttackContactFrames(game.ball);
            check(contact >= 2, "原攻擊框有真實可達窗口");
            step(game, red, true);
            check(mb.getAction() == PlayerAction.ATTACK_READY && mb.attackHitBox.enabled
                    && !mb.isHeadBlockHitBoxActive() && !mb.isBlockHitBoxActive(), "起跳準備攻擊而非攔網");
            check(mb.getCountedBlockJumps() == 0, "攻擊不占用攔網起跳次數");
            for (int tick = 1; tick <= contact + 2; tick++) step(game, red, true);
            check(game.getHitCount(red) == 0 && mb.getAction() != PlayerAction.ATTACK_SWING,
                    "只長按起跳鍵不能自動揮臂或擊球");

            game = incoming(red, true, 590, 300); mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
            step(game, red, true); step(game, red, false);
            boolean hit = false;
            for (int tick = 0; tick < 65 && !game.isRallyOverForNetwork(); tick++) {
                step(game, red, true);
                for (var e : game.contactEvents()) if (e.redSide() == red && e.kind() == ContactEvent.Kind.ATTACK) {
                    check(e.role() == 2 && e.touch() == 1, "MB 扣擊確實計本隊第一觸球"); hit = true;
                }
                if (hit) break;
                check(mb.getAction() != PlayerAction.ATTACK_SWING, "沒命中不能只播揮臂");
            }
            check(hit && game.getHitCount(red) == 1 && game.isAttackLocked(red), "實際第一球攻擊與扣球鎖定");
            check((red ? game.ball.vx : -game.ball.vx) > 0, "扣球朝向對場");
        }
    }
    private static GameModel movingBall(boolean red, double x, double y, double vx, double vy) {
        var game = incoming(red, true, x, y);
        game.ball.vx = red ? vx : -vx;
        game.ball.vy = vy;
        return game;
    }
    private static GameModel thirdTouchReturn(boolean red, double x, double y, double vx, double vy) {
        var game = movingBall(red, x, y, vx, vy);
        var other = red ? game.blueTeam : game.redTeam;
        game.recordRegularHit(!red, other.setter);
        game.recordRegularHit(!red, other.wingSpiker);
        return game;
    }
    private static GameModel quickSet(boolean defendingRed, int jumpFrames) {
        var game = incoming(defendingRed, true, 640, 560);
        var attack = defendingRed ? game.blueTeam : game.redTeam;
        for (int i = 0; i < jumpFrames; i++) {
            var jump = new TeamInput();
            jump.setterJump = i == 0;
            attack.setter.update(jump);
        }
        game.ball.x = attack.setter.hitBox.getCenterX();
        game.ball.y = attack.setter.hitBox.getCenterY() - 10;
        game.ball.syncPreviousPosition();
        var set = new TeamInput();
        set.spikeShort = true;
        new model.rally.RallyContactHandler(game).collideTeam(attack, !defendingRed, set);
        check(game.getHitCount(!defendingRed) == 2 && game.getLastHitter(!defendingRed) == attack.setter,
                "由正式 Setter 碰撞送出快攻第二球");
        return game;
    }
    private static void testQuickSetPriority() {
        for (boolean red : new boolean[]{true, false}) {
            for (int delay : new int[]{-3, 0, 3}) {
                var game = quickSet(red, 0);
                var attacker = (red ? game.blueTeam : game.redTeam).quickAttacker;
                var blocker = (red ? game.redTeam : game.blueTeam).quickAttacker;
                for (int t = Math.min(0, delay); t <= Math.max(delay, 0); t++) {
                    if (t == 0) {
                        check(blocker.firstBallAttackContactFrames(game.ball) >= 0,
                                "落空的快配會過網進防守方攻擊框 red=" + red + " delay=" + delay
                                        + " ball=" + game.ball.x + "," + game.ball.y + " vx=" + game.ball.vx);
                        var ai = new RuleBasedAi(red, new AiDifficulty(100, 100), new Random(1));
                        var bot = ai.update(AiObservation.capture(game, red));
                        check(ai.state() == RuleBasedAi.State.DEFENDING && !bot.mbActionPressed,
                                "對方快配仍能進攻，AI 不得預約第一球扣擊");
                    }
                    var defense = new ControlInput();
                    var attack = new ControlInput();
                    defense.mbActionPressed = t == 0;
                    attack.mbActionPressed = t == delay;
                    game.update(red ? defense : attack, red ? attack : defense);
                }
                check(blocker.getAction() == PlayerAction.BLOCK && !blocker.attackHitBox.enabled
                        && attacker.getAction() == PlayerAction.ATTACK_READY,
                        "快配方先跳、同幀或晚跳皆保有進攻優先權，red=" + red + " delay=" + delay);
            }
        }
    }
    private static void testUntouchedQuickSet() {
        for (boolean red : new boolean[]{true, false}) {
            for (int jumpFrames : new int[]{0, 25}) {
                var game = quickSet(red, jumpFrames);
                int frame = 0;
                while (red ? game.ball.x >= GameConfig.NET_X : game.ball.x <= GameConfig.NET_X) {
                    check(frame < 90, "無人出手的快配應自然過網");
                    check(!game.canMbAttackFirstBall(red)
                            && !AiObservation.capture(game, red).mbFirstBallWindow().reachable(),
                            "快配過網前不可預約反扣 red=" + red + " jump=" + jumpFrames + " frame=" + frame);
                    step(game, red, false);
                    frame++;
                }
                checkDefenseChoice(game, red, PlayerAction.ATTACK_READY, "留在地面的 MB 可在球心過網後反扣");
                step(game, red, false);
                for (int i = 0; i < 35 && !game.isAttackLocked(red); i++) step(game, red, true);
                check(game.isAttackLocked(red) && game.getHitCount(red) == 1, "快配過網後實際完成第一球反扣");
                System.out.printf("Quick set red=%s jump=%d first counter jump=%d%n", red, jumpFrames, frame);

                var early = quickSet(red, jumpFrames);
                for (int i = 0; i < frame - 1; i++) step(early, red, false);
                checkDefenseChoice(early, red, PlayerAction.BLOCK, "快配過網前一幀起跳仍須攔網");
                step(early, red, false);
                step(early, red, true);
                var mb = (red ? early.redTeam : early.blueTeam).quickAttacker;
                check(mb.getAction() == PlayerAction.BLOCK && !mb.attackHitBox.enabled, "過網後空中不轉扣球");

                var center = quickSet(red, jumpFrames);
                for (int i = 0; i < frame - 2; i++) step(center, red, false);
                center.ball.vx = GameConfig.NET_X - center.ball.x;
                step(center, red, false);
                check(center.ball.x == GameConfig.NET_X && center.getHitCount(!red) == 0, "到網心已清除觸球次數");
                checkDefenseChoice(center, red, PlayerAction.BLOCK, "快配球心正好在網上仍須攔網");
            }
        }
    }
    private static void checkDefenseChoice(GameModel game, boolean red, PlayerAction expected, String reason) {
        var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
        check(mb.firstBallAttackContactFrames(game.ball) >= 0, "測例必須有第一球交會 " + reason);
        check(AiObservation.capture(game, red).mbFirstBallWindow().reachable()
                == (expected == PlayerAction.ATTACK_READY), "AI 觀察 " + reason);
        step(game, red, true);
        check(mb.getAction() == expected, reason + " red=" + red);
    }
    private static void testDelayedJumpAndRelease() {
        for (boolean red : new boolean[]{true, false}) {
            var delayed = movingBall(red, 671, 595, -2, -8);
            var attack = red ? delayed.blueTeam : delayed.redTeam;
            delayed.recordRegularHit(!red, attack.setter);
            var mb = attack.quickAttacker;
            check(mb.firstBallAttackContactFrames(delayed.ball) < 0, "立刻跳會太早");
            checkDefenseChoice(delayed, red, PlayerAction.BLOCK, "能延後起跳的攻方仍有優先權");
            step(delayed, red, false);
            step(delayed, !red, true);
            step(delayed, !red, false);
            for (int i = 0; i < 20 && !delayed.isAttackLocked(!red); i++) step(delayed, !red, true);
            check(delayed.isAttackLocked(!red) && mb.getAction() == PlayerAction.ATTACK_SWING,
                    "晚兩幀跳可實際完成攻擊");

            var late = movingBall(red, 612, 413, -1, 3);
            check(!late.canMbAttackFirstBall(red), "攻方仍來得及起跳");
            for (int i = 0; i < 3; i++) step(late, red, false);
            checkDefenseChoice(late, red, PlayerAction.ATTACK_READY, "攻方已來不及，無須等過網");

            var missed = movingBall(red, 612, 413, -1, 3);
            var early = (red ? missed.blueTeam : missed.redTeam).quickAttacker;
            var jump = new TeamInput();
            jump.hasFirstRegularTouch = jump.mbActionPressed = true;
            early.update(jump);
            for (int i = 0; i < 51; i++) early.update(new TeamInput());
            checkDefenseChoice(missed, red, PlayerAction.ATTACK_READY, "攻方跳太早錯過球，不必等落地");
            check(early.jumping && early.isAttackReady(), "釋放優先權不改原空中動作");
        }
    }
    private static void testWingAndBackPriority() {
        for (boolean red : new boolean[]{true, false}) {
            for (int elapsed : new int[]{0, 6, 20}) {
                var game = movingBall(red, 727, 515, -3, -6.5);
                var attack = red ? game.blueTeam : game.redTeam;
                var block = new TeamInput();
                block.mbActionPressed = true;
                attack.quickAttacker.update(block);
                for (int i = 0; i < elapsed; i++) {
                    var run = new ControlInput();
                    run.wingActionPressed = i == 0;
                    game.update(red ? new ControlInput() : run, red ? run : new ControlInput());
                }
                checkDefenseChoice(game, red, PlayerAction.BLOCK, "WS 尚可助跑、助跑中或已起跳 " + elapsed);
            }
            for (int distance : new int[]{0, 1}) {
                var game = movingBall(red, 823, 450, -6, -6);
                var attack = red ? game.blueTeam : game.redTeam;
                game.recordRegularHit(!red, attack.setter);
                var back = attack.backPlayer;
                back.x = GameConfig.NET_X + (red ? 1 : -1) * (GameConfig.THREE_METER_PX + distance)
                        - back.imageWidth / 2.0;
                checkDefenseChoice(game, red, distance == 0 ? PlayerAction.ATTACK_READY : PlayerAction.BLOCK,
                        "後排壓線不可保留優先權，線後可合法起跳");
            }
            var consecutive = movingBall(red, 823, 450, -6, -6);
            var last = (red ? consecutive.blueTeam : consecutive.redTeam).backPlayer;
            last.x = GameConfig.NET_X + (red ? 1 : -1) * (GameConfig.THREE_METER_PX + 1) - last.imageWidth / 2.0;
            checkDefenseChoice(consecutive, red, PlayerAction.ATTACK_READY, "排除剛接過第一球的後排");
        }
    }
    private static void testEarlyJumpAndContactBoundary() {
        for (boolean red : new boolean[]{true, false}) {
            for (int wait = 0; wait <= 2; wait++) {
                var game = movingBall(red, GameConfig.NET_X + 4, 415, -4, 3);
                var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
                for (int i = 0; i < wait; i++) step(game, red, false);
                step(game, red, true);
                if (wait == 2) {
                    check(mb.getAction() == PlayerAction.BLOCK, "等到過網才跳已錯過交會，保留攔網");
                    continue;
                }
                check(mb.getAction() == PlayerAction.ATTACK_READY && mb.getCountedBlockJumps() == 0,
                        "過網前及網心均可提前起跳，不占攔網次數，red=" + red + " wait=" + wait);
                step(game, red, false);
                for (int i = 0; i < 20 && !game.isAttackLocked(red); i++) step(game, red, true);
                check(game.isAttackLocked(red) && game.getHitCount(red) == 1
                        && mb.getAction() == PlayerAction.ATTACK_SWING, "提前起跳後確實完成第一球扣擊");
            }

            // 球已在攻擊框內，依序經過對場、網心、本場；持續按住第二次按鍵。
            var game = thirdTouchReturn(red, GameConfig.NET_X + 12, 413, -1, 3);
            var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
            step(game, red, true);
            step(game, red, false);
            for (int i = 2; i <= 12; i++) {
                if (i >= 11) check(mb.attackHitBox.intersectsBall(game.ball), "跨網邊界測例須實際進框");
                step(game, red, true);
                check(!game.isAttackLocked(red) && game.getHitCount(red) == 0
                        && mb.getAction() == PlayerAction.ATTACK_READY, "球心尚未進本場不得揮臂");
            }
            step(game, red, true);
            check(game.isAttackLocked(red) && game.getHitCount(red) == 1, "球心進入己方才可命中");
        }
    }
    private static void testBlockPriority() {
        for (boolean red : new boolean[]{true, false}) {
            for (int wait : new int[]{0, 2, 3}) {
                var game = movingBall(red, GameConfig.NET_X + 2, 315, -1, -1);
                var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
                game.lockAttack(!red);
                game.recordHit(!red, (red ? game.blueTeam : game.redTeam).wingSpiker);
                for (int i = 0; i < wait; i++) step(game, red, false);
                check(mb.firstBallAttackContactFrames(game.ball) >= 0, "扣球測例須可達");
                step(game, red, true);
                check(mb.getAction() == PlayerAction.BLOCK, "對方扣球優先攔網，抵達網心清除觸球次數後仍成立");
                game.recordRegularHit(!red, (red ? game.blueTeam : game.redTeam).backPlayer);
                step(game, red, false);
                step(game, red, true);
                check(mb.getAction() == PlayerAction.BLOCK && !mb.attackHitBox.enabled, "空中不可改為攻擊");
            }
            for (var game : new GameModel[]{movingBall(red, 620, 500, -2, -1),
                    movingBall(red, 604, 415, 1, 3), movingBall(red, GameConfig.NET_X, 315, 0, 0)}) {
                step(game, red, true);
                check((red ? game.redTeam : game.blueTeam).quickAttacker.getAction() == PlayerAction.BLOCK,
                        "先撞網、遠離本場或停在網心，皆不可預判成攻擊");
            }
        }
    }
    private static void testUnreachableAndServe() {
        for (boolean red : new boolean[]{true, false}) {
            for (double x : new double[]{300, 650}) {
                var game = incoming(red, true, x, 300);
                var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
                check(mb.firstBallAttackContactFrames(game.ball) < 0, "開網或對場配球不可當貼網第一球");
                step(game, red, true);
                check(mb.getAction() == PlayerAction.BLOCK, "不可達時保留原攔網動作");
            }
            var serve = incoming(red, false, 590, 300);
            var mb = (red ? serve.redTeam : serve.blueTeam).quickAttacker;
            check(!serve.canMbAttackFirstBall(red), "對方發球不允許第一球扣擊");
            step(serve, red, true);
            check(mb.getAction() == PlayerAction.BLOCK, "接發時同鍵仍為攔網，攔到發球仍由原犯規規則裁決");
            var earlyServe = incoming(red, false, GameConfig.NET_X + 4, 415);
            earlyServe.ball.vx = red ? -4 : 4;
            earlyServe.ball.vy = 3;
            step(earlyServe, red, true);
            check((red ? earlyServe.redTeam : earlyServe.blueTeam).quickAttacker.getAction() == PlayerAction.BLOCK,
                    "發球即使預測可達也不能提前起跳攻擊");
        }
    }
    private static void testNetworkPrediction() {
        for (boolean red : new boolean[]{true, false}) {
            var server = incoming(red, true, 590, 300);
            var client = incoming(red, true, 590, 300);
            var input = new ControlInput(); input.mbActionPressed = true;
            double x = client.ball.x, y = client.ball.y, vx = client.ball.vx, vy = client.ball.vy;
            step(server, red, true);
            client.updateForNetworkPrediction(input, red);
            var serverMb = (red ? server.redTeam : server.blueTeam).quickAttacker;
            var clientMb = (red ? client.redTeam : client.blueTeam).quickAttacker;
            check(serverMb.getAction() == clientMb.getAction() && clientMb.getAction() == PlayerAction.ATTACK_READY,
                    "Server 與本地 Client 使用同一個起跳判斷");
            client.updateForNetworkPrediction(new ControlInput(), red);
            for (int tick = 0; tick < 30; tick++) client.updateForNetworkPrediction(input, red);
            check(client.ball.x == x && client.ball.y == y && client.ball.vx == vx && client.ball.vy == vy
                    && client.getHitCount(red) == 0 && clientMb.getAction() != PlayerAction.ATTACK_SWING,
                    "Client 預測不扣球、不計次、不自行播放成功揮臂");
        }
    }
    private static void testAiFirstAttack() {
        for (boolean red : new boolean[]{true, false}) {
            for (int ability : new int[]{20, 60, 100}) {
                int hits = 0;
                for (int seed = 0; seed < 12; seed++) {
                    var game = incoming(red, true, 590, 240);
                    // 對手殘留的揮臂不能讓舊攔網計畫搶走已可達的第一球攻擊窗口。
                    (red ? game.blueTeam : game.redTeam).wingSpiker.startAttackSwingAnimation();
                    var ai = new RuleBasedAi(red, new AiDifficulty(100, ability), new Random(seed));
                    for (int tick = 0; tick < 130 && !game.isRallyOverForNetwork(); tick++) {
                        var input = ai.update(AiObservation.capture(game, red));
                        if (input.mbActionPressed) check(ai.state() == RuleBasedAi.State.ATTACKING,
                                "第一球攻擊意圖須有對應的 AI 狀態");
                        game.update(red ? input : new ControlInput(), red ? new ControlInput() : input);
                        boolean hit = game.contactEvents().stream().anyMatch(e -> e.redSide() == red && e.role() == 2
                                && e.kind() == ContactEvent.Kind.ATTACK && e.touch() == 1);
                        if (hit) {
                            hits++;
                            ai.update(AiObservation.capture(game, red));
                            check(ai.statistics().details().keySet().stream().anyMatch(d -> d.key().own() && d.key().role() == 2
                                    && d.key().touch() == 1 && d.context().setting() == model.ai.AiMatchStatistics.Setting.NONE
                                    && d.context().tempo() == model.ai.AiMatchStatistics.Tempo.UNKNOWN),
                                    "第一球獨立記錄，不沿用上一輪舉球節奏");
                            check(ai.statistics().blocks().predictions() == 0, "第一球攻擊起跳不冒充攔網預判");
                            check(ai.statistics().plans().get(model.ai.AiMatchStatistics.Tactic.ATTACK).completed() == 1,
                                    "真正命中第一球才記進攻安排完成");
                            break;
                        }
                    }
                }
                check(hits > 0, "AI 必須真正完成貼網第一球扣擊，不是只起跳");
                System.out.printf("MB first attack side=%s skill=%d hits=%d/12%n", red, ability, hits);
            }
        }
    }
    private static void testAiEarlyJumpAndLaterShot() {
        for (boolean red : new boolean[]{true, false}) {
            // 首次進框時所有球路都不安全，下一幀才可吊球。
            var game = thirdTouchReturn(red, 675, 585, -3.5, -8);
            var ai = new RuleBasedAi(red, new AiDifficulty(100, 100), new Random(1));
            var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
            int launched = -1;
            boolean waitedInBox = false;
            for (int tick = 0; tick < 35 && !game.isAttackLocked(red); tick++) {
                var observation = AiObservation.capture(game, red);
                var input = ai.update(observation);
                if (tick == 0) check(ai.state() == RuleBasedAi.State.ATTACKING && !input.mbActionPressed,
                        "過網前即評估後續安全球路，仍須等待反應");
                if (launched < 0 && input.mbActionPressed) {
                    launched = tick;
                    check(observation.ball().x() > GameConfig.NET_X, "AI 在過網前起跳");
                }
                if (!waitedInBox && observation.ball().x() < GameConfig.NET_X
                        && mb.attackHitBox.intersectsBall(game.ball)) {
                    check(!input.mbActionPressed, "首次交會沒有安全球路，應等待");
                    waitedInBox = true;
                }
                game.update(red ? input : new ControlInput(), red ? new ControlInput() : input);
                check(mb.getAction() != PlayerAction.BLOCK, "防守規劃不得搶先攔網");
            }
            check(launched > 0 && waitedInBox && game.isAttackLocked(red) && game.getHitCount(red) == 1
                    && mb.getAction() == PlayerAction.ATTACK_SWING, "AI 實際完成後續安全擊球");
        }
    }
    private static void testAiDefendsSpike() {
        for (boolean red : new boolean[]{true, false}) {
            var game = movingBall(red, 630, 290, -1, 0);
            var other = red ? game.blueTeam : game.redTeam;
            game.lockAttack(!red);
            game.recordHit(!red, other.wingSpiker);
            var ai = new RuleBasedAi(red, new AiDifficulty(100, 100), new Random(1));
            var mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
            check(mb.firstBallAttackContactFrames(game.ball) >= 0, "對方出手的測例也有幾何交會");
            for (int tick = 0; tick < 30 && !mb.jumping; tick++) {
                var input = ai.update(AiObservation.capture(game, red));
                check(ai.state() == RuleBasedAi.State.DEFENDING, "對方扣球不可搶排第一球攻擊");
                game.update(red ? input : new ControlInput(), red ? new ControlInput() : input);
            }
            check(mb.getAction() == PlayerAction.BLOCK, "AI 保留原防守反應並能實際起跳攔網");

            game = movingBall(red, 630, 290, -1, 0);
            ai = new RuleBasedAi(red, new AiDifficulty(100, 100), new Random(1));
            mb = (red ? game.redTeam : game.blueTeam).quickAttacker;
            for (int tick = 0; tick < 30 && !mb.jumping; tick++) {
                var input = ai.update(AiObservation.capture(game, red));
                game.update(red ? input : new ControlInput(), red ? new ControlInput() : input);
            }
            check(mb.getAction() == PlayerAction.ATTACK_READY, "相同的一般送球可提前準備攻擊");
            game.lockAttack(!red);
            game.recordHit(!red, (red ? game.blueTeam : game.redTeam).wingSpiker);
            var defense = ai.update(AiObservation.capture(game, red));
            game.update(red ? defense : new ControlInput(), red ? new ControlInput() : defense);
            check(ai.state() == RuleBasedAi.State.DEFENDING && mb.getAction() == PlayerAction.ATTACK_READY,
                    "起跳後對手才扣球，隊友應恢復防守，空中 MB 不轉攔網");
        }
    }
    private static void testCopyAndReset() {
        var quick = quickSet(true, 25);
        quick.recordRegularHit(false, quick.blueTeam.wingSpiker);
        check(quick.canMbAttackFirstBall(true), "第三球一般送球可恢復提前起跳");
        quick = quickSet(true, 0);
        quick.recordBlock(true, quick.redTeam.quickAttacker);
        check(!quick.captureRallyContacts().lastTouchWasQuickSet(), "攔網後不沿用快配");
        quick = quickSet(true, 0);
        quick.restart();
        check(!quick.captureRallyContacts().lastTouchWasQuickSet(), "整場重開清除快配");
        var input = new TeamInput(); input.canMbAttackFirstBall = true;
        check(input.copy().canMbAttackFirstBall && input.mirroredHorizontally().canMbAttackFirstBall,
                "模型上下文複製保留第一球能力，方向不重複翻轉");
        var game = incoming(true, true, 590, 300); game.restart();
        check(!game.canMbAttackFirstBall(true), "整場重開不得沿用前球第一球能力");
        step(game, true, true);
        check(game.redTeam.quickAttacker.getAction() == PlayerAction.BLOCK, "重用上下文不殘留第一球攻擊資格");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
