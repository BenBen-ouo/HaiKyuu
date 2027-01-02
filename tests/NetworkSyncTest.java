package network;

import java.net.InetAddress;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import network.TimingDiagnostics.Metric;
import network.TimingDiagnostics.Mode;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import model.GameModel;
import model.effect.BlockTouchEffect;
import model.TeamInput;
import model.player.PlayerAction;
import model.serve.ServeState;

/** 可用 java -cp build network.NetworkSyncTest 執行的封包與亂序測試。 */
public final class NetworkSyncTest {
    public static void main(String[] args) throws Exception {
        testWorldSnapshotRoundTripAndOrdering();
        testTypedRallyContactSnapshot();
        testBlockJumpCountSnapshot();
        testBlockPhaseIsIndependentOfAssetName();
        testClientAirSetWaitsForAuthority();
        testBackRunStagesInClientPrediction();
        testScoreLockResetsClientAcceleration();
        testRallyContactsWithoutReliableEvent();
        testReliableEventRestoresContactHistory();
        testReliableEventsStayInOrder();
        testServerKeepsUnacknowledgedEvents();
        testControlsStayInOrder();
        testInputSamplesDoNotInventCombinations();
        testMotionSnapshotKeepsAnimationAlive();
        testAuthoritativeAttackSwingSnapshot();
        testMbSnapshotReconcilesActionAndAsset();
        testMbFirstBallAttackSnapshot();
        testMbEarlyJumpPrediction();
        testQuickSetPrediction();
        testAirSetInputAndSnapshotAnimation();
        testJumpServeInputAndTossEvent();
        testRemoteInterpolationStopsAfterBoundedExtrapolation();
        testSnapshotDrivenVisualEffects();
        testConfirmedBlockTouchHints();
        testNewRulesAndConfirmedLanding();
        testCloseAfterRemoteAbort();
        testClientInitializationFailureClosesTransport();
        testInvalidPacketsAreRejected();
        testResetClearsConfirmedEffects();
        testConnectionTimeouts();
        testDiagnosticFailureDisablesQueue();
        testSnapshotArrivalAndApplyTiming();
        testDiagnosticOutput();
        testDiagnosticRotation();
        testDiagnosticBacklog();
        testServerCloseBeforeRun();
        if (args.length > 0 && "loopback".equals(args[0])) {
            testLocalLoopback();
        }
        awaitMatchWorkerShutdown();
        System.out.println("NetworkSyncTest passed");
    }

    private static void testScoreLockResetsClientAcceleration() {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel client = new GameModel();
            client.getServeHandler().setWaitingForServe(false);
            var back = (redSide ? client.redTeam : client.blueTeam).backPlayer;
            TeamInput run = new TeamInput();
            run.backRight = redSide;
            run.backLeft = !redSide;
            for (int tick = 0; tick <= model.GameConfig.BACK_RUN_FOURTH_STAGE_END_FRAMES; tick++) {
                client.updateForNetworkPrediction(run, redSide);
            }
            check(Math.abs(back.vx) == model.GameConfig.BACK_RUN_MAX_SPEED, "Client 先達到第五階速度");
            // FLOW 事件會先歸位，再套用鎖定階段；即使沒有中間預測 tick 也須清理累計。
            back.applyNetworkAction(PlayerAction.IDLE, back.assetName, 0);
            client.applyNetworkRallyPhase(true, 30);
            client.applyNetworkRallyPhase(false, 0);
            client.updateForNetworkPrediction(run, redSide);
            check(Math.abs(back.vx) == model.GameConfig.BACK_RUN_START_SPEED,
                    "兩側 Client 下一球不沿用上一球的加速累計");
        }
    }

    private static void testTypedRallyContactSnapshot() throws Exception {
        var red = new model.rally.RallyContactSnapshot.TeamContacts(2, 1, true, true, false, true);
        var blue = new model.rally.RallyContactSnapshot.TeamContacts(0, 2, false, false, true, false);
        var contacts = new model.rally.RallyContactSnapshot(red, blue, false, true, false, true);
        GameModel authoritative = new GameModel();
        authoritative.applyNetworkRallyContactState(contacts);
        check(authoritative.captureRallyContacts().equals(contacts),
                "型別化回合資料一次套用，不交換紅藍欄位或漏掉接球／扣球鎖定");
        GameModel client = new GameModel();
        snapshot(1, 0, Packet.WorldSnapshot.from(authoritative, 0)).snapshot.rallyContacts.applyTo(client);
        check(client.captureRallyContacts().equals(contacts), "回合資料經封包往返保持全部語意欄位");
    }

    private static void testBackRunStagesInClientPrediction() throws Exception {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel predicted = new GameModel();
            predicted.getServeHandler().setWaitingForServe(false);
            TeamInput run = new TeamInput();
            run.backRight = redSide;
            run.backLeft = !redSide;
            var player = (redSide ? predicted.redTeam : predicted.blueTeam).backPlayer;
            double[] speeds = {model.GameConfig.BACK_RUN_START_SPEED, model.GameConfig.BACK_RUN_SECOND_STAGE_SPEED,
                    model.GameConfig.BACK_RUN_THIRD_STAGE_SPEED, model.GameConfig.BACK_RUN_FOURTH_STAGE_SPEED,
                    model.GameConfig.BACK_RUN_MAX_SPEED};
            double[] durationsSeconds = {.1, .2, .2, .2, .1};
            for (int stage = 0; stage < speeds.length; stage++) {
                double speed = speeds[stage];
                predicted.updateForNetworkPrediction(Packet.decodeInput(Packet.encodeInput(run)), redSide);
                check(Math.abs(player.vx) == speed, "兩側 Client 預測使用相同後排移速階段");
                GameModel remote = new GameModel();
                var state = snapshot(1, 0, Packet.WorldSnapshot.from(predicted, 0)).snapshot;
                (redSide ? state.redTeam : state.blueTeam).applyMotionTo(redSide ? remote.redTeam : remote.blueTeam);
                check((redSide ? remote.redTeam : remote.blueTeam).backPlayer.vx == player.vx,
                        "每階段帶方向的移速可經權威快照傳遞");
                int durationFrames = (int) Math.round(model.GameConfig.TICKS_PER_SECOND * durationsSeconds[stage]);
                for (int tick = 1; tick < durationFrames; tick++) {
                    predicted.updateForNetworkPrediction(run, redSide);
                }
            }
        }
    }

    private static void testInputSamplesDoNotInventCombinations() throws Exception {
        ServerPlayerSlot slot = new ServerPlayerSlot(true, 1, InetAddress.getLoopbackAddress(), 1);
        TeamInput lob = new TeamInput();
        lob.spikeLob = true;
        TeamInput flat = new TeamInput();
        flat.spikeFlat = true;
        flat.wingActionPressed = true;
        acceptInput(slot, 1, lob);
        acceptInput(slot, 2, flat);
        acceptInput(slot, 3, new TeamInput());
        model.ControlInput first = Packet.decodeInput(slot.takeInputMaskForTick());
        model.ControlInput second = Packet.decodeInput(slot.takeInputMaskForTick());
        model.ControlInput released = Packet.decodeInput(slot.takeInputMaskForTick());
        check(first.spikeLob && !first.spikeFlat && !second.spikeLob && second.spikeFlat && second.wingActionPressed,
                "依序使用完整樣本，不合成不同時間的長吊球組合");
        check(!released.wingActionPressed && slot.takeInputMaskForTick() == 0, "短按與放開保留，沒有樣本時延續最近狀態");
        acceptInput(slot, 4, flat);
        acceptInput(slot, 3, lob);
        check(Packet.decodeInput(slot.takeInputMaskForTick()).wingActionPressed, "丟棄過期樣本，放開再按仍成立");
        for (int i = 5; i < 100; i++) acceptInput(slot, i, flat);
        check(!slot.hasInputOverflowed(), "同一持續按鍵的心跳不累積延遲");
        for (int i = 100; i < 150; i++) acceptInput(slot, i, i % 2 == 0 ? lob : flat);
        check(slot.hasInputOverflowed(), "異常輸入積壓明確回報，不默默遺失必要邊緣或無限累積");
    }

    private static void acceptInput(ServerPlayerSlot slot, int sequence, TeamInput input) throws Exception {
        byte[] data = UdpCodec.input(slot.sessionToken, sequence, Packet.encodeInput(input));
        slot.acceptInput((UdpCodec.InputFrame) UdpCodec.decode(data, data.length));
    }

    private static void testWorldSnapshotRoundTripAndOrdering() throws Exception {
        GameModel model = new GameModel();
        model.ball.x = 312.5;
        model.redTeam.setter.x = 345.5;
        model.spikeEffect.startSpikeTrail(true);
        Packet.WorldSnapshot state = Packet.WorldSnapshot.from(model, 0);
        UdpCodec.WorldSnapshotFrame first = snapshot(1, 0, state);
        check(first.snapshot.ball.x == 312.5
                        && first.snapshot.redTeam.players.get(1).x == 345.5
                        && first.snapshot.blueTeam.players.size() == 4
                        && first.snapshot.spikeTrailActive && first.snapshot.spikeTrailRedSide,
                "即時快照包含球、雙方球員及純視覺軌跡狀態");

        WorldSnapshotInbox inbox = new WorldSnapshotInbox();
        check(inbox.offer(first, 0) == first, "初始快照可立即套用");
        UdpCodec.WorldSnapshotFrame future = snapshot(2, 1, Packet.WorldSnapshot.from(model, 1));
        UdpCodec.WorldSnapshotFrame newer = snapshot(3, 1, Packet.WorldSnapshot.from(model, 1));
        check(inbox.offer(future, 0) == future && inbox.offer(newer, 0) == newer,
                "位置快照不因可靠事件尚未抵達而停止");
        check(inbox.offer(future, 1) == null, "過期快照不倒退球員位置");
        UdpCodec.WorldSnapshotFrame oldRevision = snapshot(4, 0, Packet.WorldSnapshot.from(model, 0));
        check(inbox.offer(oldRevision, 1) == null, "舊碰撞版本不得覆蓋較新位置");
    }

    private static void testBlockPhaseIsIndependentOfAssetName() throws Exception {
        GameModel server = new GameModel();
        TeamInput block = new TeamInput();
        block.mbActionPressed = true;
        var mb = server.redTeam.quickAttacker;
        mb.update(block);
        for (int i = 1; i < 15; i++) mb.update(new TeamInput());
        check(mb.isBlockHitBoxActive(), "攔網伸手階段啟用手部框");
        mb.assetName = "renamed-block-sprite.png";
        check(mb.isBlockHitBoxActive(), "素材改名不改變攔網碰撞階段");
        GameModel client = new GameModel();
        snapshot(1, 0, Packet.WorldSnapshot.from(server, 0)).snapshot.redTeam.applyMotionTo(client.redTeam);
        check(client.redTeam.quickAttacker.isBlockHitBoxActive()
                        && client.redTeam.quickAttacker.assetName.equals(mb.assetName),
                "攔網階段與圖片共同同步，不反推檔名");
        Packet.PlayerState[] states = {Packet.PlayerState.from(mb)};
        Packet.TeamState detached = new Packet.TeamState(states);
        states[0] = null;
        check(detached.players.get(0) != null, "封包隊伍不共享建構端的可變陣列");
        boolean immutable = false;
        try { detached.players.clear(); } catch (UnsupportedOperationException expected) { immutable = true; }
        check(immutable, "封包發布後無法修改隊伍集合");
    }

    private static void testClientAirSetWaitsForAuthority() {
        for (boolean redSide : new boolean[]{true, false}) {
            for (boolean wing : new boolean[]{true, false}) {
                GameModel model = new GameModel();
                model.getServeHandler().setRedServing(redSide);
                model.getServeHandler().setWaitingForServe(false);
                var own = redSide ? model.redTeam : model.blueTeam;
                var opponent = redSide ? model.blueTeam : model.redTeam;
                model.recordRegularHit(!redSide, opponent.backPlayer);
                model.recordRegularHit(redSide, own.setter);
                var player = wing ? own.wingSpiker : own.backPlayer;
                player.applyNetworkAction(PlayerAction.ATTACK_READY, "test-ready.png", 0);
                player.jumping = true;
                player.y -= 80;
                player.attackHitBox.enable();
                model.ball.x = player.attackHitBox.getCenterX();
                model.ball.y = player.attackHitBox.getCenterY();
                TeamInput input = new TeamInput();
                input.wingActionPressed = wing;
                input.backJump = !wing;
                input.airSetModifier = true;
                double ballY = model.ball.y;
                model.updateForNetworkPrediction(input, redSide);
                check(player.getAction() != PlayerAction.AIR_SETTING && model.ball.y == ballY,
                        "左右 WS／後排的成功空中舉球動畫與碰球均等待 Server 確認");
            }
        }
    }

    private static void testMbFirstBallAttackSnapshot() throws Exception {
        for (boolean red : new boolean[]{true, false}) {
            var server = new GameModel();
            server.getServeHandler().setRedServing(!red);
            server.getServeHandler().setWaitingForServe(false);
            var own = red ? server.redTeam : server.blueTeam;
            var other = red ? server.blueTeam : server.redTeam;
            server.recordRegularHit(red, own.backPlayer);
            server.recordRegularHit(!red, other.backPlayer);
            server.ball.x = red ? 590 : 610; server.ball.y = 300;
            server.ball.vx = server.ball.vy = 0; server.ball.syncPreviousPosition();
            var press = new model.ControlInput(); press.mbActionPressed = true;
            server.update(red ? press : new model.ControlInput(), red ? new model.ControlInput() : press);
            server.update(new model.ControlInput(), new model.ControlInput());
            for (int tick = 0; tick < 70 && server.getHitCount(red) == 0; tick++)
                server.update(red ? press : new model.ControlInput(), red ? new model.ControlInput() : press);
            check(server.getHitCount(red) == 1 && server.isAttackLocked(red), "Server 確實完成 MB 第一球扣擊");
            var decoded = snapshot(1, 0, Packet.WorldSnapshot.from(server, 0)).snapshot;
            var client = new GameModel();
            decoded.rallyContacts.applyTo(client);
            decoded.redTeam.applyMotionTo(client.redTeam);
            decoded.blueTeam.applyMotionTo(client.blueTeam);
            var mb = (red ? client.redTeam : client.blueTeam).quickAttacker;
            check(client.getHitCount(red) == 1 && client.isAttackLocked(red)
                            && mb.getAction() == PlayerAction.ATTACK_SWING && mb.assetName.equals(own.quickAttacker.assetName),
                    "既有快照完整同步第一觸球、攻擊鎖定與揮臂圖片，不新增輸入 bit");
        }
    }

    private static void testMbEarlyJumpPrediction() throws Exception {
        for (boolean red : new boolean[]{true, false}) {
            for (boolean spike : new boolean[]{false, true}) {
                var server = new GameModel();
                server.getServeHandler().setRedServing(!red);
                server.getServeHandler().setWaitingForServe(false);
                var own = red ? server.redTeam : server.blueTeam;
                var other = red ? server.blueTeam : server.redTeam;
                server.recordRegularHit(red, own.backPlayer);
                server.recordRegularHit(!red, other.backPlayer);
                if (spike) {
                    server.lockAttack(!red);
                    server.recordHit(!red, other.wingSpiker);
                }
                server.ball.x = model.GameConfig.NET_X + (red ? 4 : -4);
                server.ball.y = 415;
                server.ball.vx = red ? -4 : 4;
                server.ball.vy = 3;
                server.ball.syncPreviousPosition();
                checkMbPrediction(server, red, spike ? PlayerAction.BLOCK : PlayerAction.ATTACK_READY);
            }
            for (int elapsed : new int[]{0, 3, 6}) {
                var server = new GameModel();
                server.getServeHandler().setRedServing(!red);
                server.getServeHandler().setWaitingForServe(false);
                var other = red ? server.blueTeam : server.redTeam;
                server.recordRegularHit(red, (red ? server.redTeam : server.blueTeam).backPlayer);
                server.recordRegularHit(!red, other.backPlayer);
                server.recordRegularHit(!red, other.setter);
                // WS 尚未助跑、已開始助跑、錯過助跑時間，均使用快照可見的站位與動作。
                var block = new TeamInput();
                block.mbActionPressed = true;
                other.quickAttacker.update(block);
                server.ball.x = model.GameConfig.NET_X + (red ? 127 : -127);
                server.ball.y = 515;
                server.ball.vx = red ? -3 : 3;
                server.ball.vy = -6.5;
                server.ball.syncPreviousPosition();
                for (int i = 0; i < elapsed; i++) {
                    var approach = new TeamInput();
                    approach.wingActionPressed = elapsed == 3 && i == 0;
                    server.update(red ? new TeamInput() : approach, red ? approach : new TeamInput());
                }
                checkMbPrediction(server, red, elapsed == 6 ? PlayerAction.ATTACK_READY : PlayerAction.BLOCK);
            }
        }
    }

    private static void testQuickSetPrediction() throws Exception {
        for (boolean red : new boolean[]{true, false}) {
            for (int wait = 0; wait <= 2; wait++) {
                var server = new GameModel();
                server.getServeHandler().setRedServing(!red);
                server.getServeHandler().setWaitingForServe(false);
                var attack = red ? server.blueTeam : server.redTeam;
                server.recordRegularHit(red, (red ? server.redTeam : server.blueTeam).backPlayer);
                server.recordRegularHit(!red, attack.backPlayer);
                server.ball.x = attack.setter.hitBox.getCenterX();
                server.ball.y = attack.setter.hitBox.getCenterY() - 10;
                server.ball.syncPreviousPosition();
                var set = new TeamInput();
                set.spikeShort = true;
                new model.rally.RallyContactHandler(server).collideTeam(attack, !red, set);
                var client = new GameModel();
                event(1, Packet.EventType.SETTER_CONTACT, Packet.CompactState.from(server)).state.applyToForClient(client);
                check(client.captureRallyContacts().lastTouchWasQuickSet()
                        && client.captureRallyContacts().equals(server.captureRallyContacts()), "快配經可靠事件還原");

                // 固定在可達的網前、網心、過網三幀，網心的觸球次數已歸零。
                server.ball.x = model.GameConfig.NET_X + (red ? 2 : -2);
                server.ball.y = 370;
                server.ball.vx = red ? -2 : 2;
                server.ball.vy = 0;
                server.ball.syncPreviousPosition();
                for (int i = 0; i < wait; i++) server.update(new TeamInput(), new TeamInput());
                checkMbPrediction(server, red, wait < 2 ? PlayerAction.BLOCK : PlayerAction.ATTACK_READY);
            }
        }
    }

    private static void checkMbPrediction(GameModel server, boolean red, PlayerAction expected) throws Exception {
        var snapshot = snapshot(1, 0, Packet.WorldSnapshot.from(server, 0)).snapshot;
        var client = new GameModel();
        client.getServeHandler().setWaitingForServe(false);
        snapshot.ball.applyTo(client.ball);
        snapshot.rallyContacts.applyTo(client);
        snapshot.redTeam.applyMotionTo(client.redTeam);
        snapshot.blueTeam.applyMotionTo(client.blueTeam);
        var press = Packet.decodeInput(Packet.INPUT_MB_ACTION);
        client.updateForNetworkPrediction(press, red);
        server.update(red ? press : new TeamInput(), red ? new TeamInput() : press);
        var predicted = (red ? client.redTeam : client.blueTeam).quickAttacker;
        var actual = (red ? server.redTeam : server.blueTeam).quickAttacker;
        check(predicted.getAction() == expected && actual.getAction() == expected,
                "左右快照往返後，Client 與 Server 的攻擊優先權一致 " + expected);
        check(client.ball.x == snapshot.ball.x && client.ball.y == snapshot.ball.y
                && client.getHitCount(red) == 0 && !client.isAttackLocked(red),
                "提前起跳預測不推進權威球或預判觸球");
    }

    private static void testBlockJumpCountSnapshot() throws Exception {
        GameModel server = new GameModel();
        TeamInput block = new TeamInput();
        block.mbActionPressed = true;
        block.opponentHasFirstRegularTouch = true;
        server.redTeam.quickAttacker.update(block);
        Packet.WorldSnapshot decoded = snapshot(1, 0, Packet.WorldSnapshot.from(server, 0)).snapshot;
        GameModel client = new GameModel();
        decoded.redTeam.applyMotionTo(client.redTeam);
        check(client.redTeam.quickAttacker.getCountedBlockJumps() == 1
                        && client.redTeam.quickAttacker.hasSeenOpponentFirstTouch(),
                "攔網起跳次數與啟用狀態隨快照同步");
    }

    private static void testJumpServeInputAndTossEvent() throws Exception {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel server = new GameModel();
            server.getServeHandler().setRedServing(redSide);
            server.getServeHandler().setWaitingForServe(true);
            TeamInput local = new TeamInput();
            local.servePressed = true;
            local.backJump = true;
            local.backDive = true;
            local.backRight = true; // 兩台 Client 均用 D 朝網。
            local.spikeFlat = true;
            model.ControlInput decoded = Packet.decodeInput(Packet.encodeInput(local));
            model.ControlInput world = redSide ? decoded : decoded.mirroredHorizontally();
            server.update(redSide ? world : new TeamInput(), redSide ? new TeamInput() : world);
            check(server.getServeHandler().getState() == ServeState.JUMP_TOSS,
                    "紅藍連線輸入均可用 D+Space 開始跳發拋球");
            byte[] encoded = UdpCodec.event(7, 1, 1, Packet.EventType.JUMP_TOSS, 1,
                    Packet.CompactState.from(server));
            UdpCodec.Event event = (UdpCodec.Event) UdpCodec.decode(encoded, encoded.length);
            GameModel client = new GameModel();
            event.state.applyToForClient(client);
            check(event.type == Packet.EventType.JUMP_TOSS
                            && client.getServeHandler().getState() == ServeState.JUMP_TOSS
                            && Math.abs(client.ball.x - server.ball.x) < 1e-9
                            && Math.abs(client.ball.vy - server.ball.vy) < 1e-9,
                    "跳發拋球以可靠事件傳遞階段，球以 Server 狀態同步");
        }
    }

    private static UdpCodec.WorldSnapshotFrame snapshot(int sequence, int revision,
                                                         Packet.WorldSnapshot state) throws Exception {
        byte[] bytes = UdpCodec.worldSnapshot(7, sequence, sequence, state);
        check(bytes.length < 1400, "即時快照應避免超過常見網路 MTU 而被分片");
        UdpCodec.WorldSnapshotFrame decoded = (UdpCodec.WorldSnapshotFrame) UdpCodec.decode(bytes, bytes.length);
        check(decoded.snapshotSequence == sequence && decoded.snapshot.collisionRevision == revision,
                "即時快照保留序號與事件版本");
        return decoded;
    }

    private static void testRallyContactsWithoutReliableEvent() throws Exception {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel server = new GameModel();
            GameModel client = new GameModel();
            server.getServeHandler().setRedServing(!redSide);
            model.player.Team team = redSide ? server.redTeam : server.blueTeam;
            server.recordRegularHit(redSide, team.backPlayer);
            server.recordRegularHit(redSide, team.wingSpiker);
            Packet.WorldSnapshot secondTouch = snapshot(10, 0, Packet.WorldSnapshot.from(server, 0)).snapshot;
            secondTouch.rallyContacts.applyTo(client);
            check(client.getHitCount(redSide) == 2
                            && client.getLastHitter(redSide) == (redSide
                            ? client.redTeam.wingSpiker : client.blueTeam.wingSpiker)
                            && client.isServeReceptionComplete(),
                    "一般第二球即使沒有可靠事件，Client 仍校正觸球次數、上一觸球者與接發狀態");

            server.recordRegularHit(redSide, team.quickAttacker);
            snapshot(11, 0, Packet.WorldSnapshot.from(server, 0))
                    .snapshot.rallyContacts.applyTo(client);
            check(client.getHitCount(redSide) == 3, "一般第三球也由即時快照校正");

            server.resetCounters();
            snapshot(12, 0, Packet.WorldSnapshot.from(server, 0))
                    .snapshot.rallyContacts.applyTo(client);
            check(client.getHitCount(redSide) == 0 && client.getLastHitter(redSide) == null,
                    "過網清零即使沒有可靠事件，Client 仍同步歸零");
        }
    }

    private static void testReliableEventRestoresContactHistory() throws Exception {
        for (boolean redSide : new boolean[]{true, false}) {
            GameModel firstSetter = new GameModel();
            model.player.Team firstTeam = redSide ? firstSetter.redTeam : firstSetter.blueTeam;
            firstSetter.recordHit(redSide, firstTeam.setter);
            firstSetter.recordHit(redSide, firstTeam.backPlayer);
            GameModel firstClient = new GameModel();
            event(1, Packet.EventType.SETTER_CONTACT, Packet.CompactState.from(firstSetter))
                    .state.applyTo(firstClient);
            check(firstClient.hasSetterTouched(redSide) && firstClient.canSetterTouch(redSide),
                    "Setter 接第一球後，可靠事件保留第三球可再碰的歷史");

            GameModel secondSetter = new GameModel();
            model.player.Team secondTeam = redSide ? secondSetter.redTeam : secondSetter.blueTeam;
            secondSetter.recordHit(redSide, secondTeam.backPlayer);
            secondSetter.recordHit(redSide, secondTeam.setter);
            GameModel secondClient = new GameModel();
            event(2, Packet.EventType.SETTER_CONTACT, Packet.CompactState.from(secondSetter))
                    .state.applyTo(secondClient);
            check(secondClient.hasSetterTouched(redSide) && !secondClient.canSetterTouch(redSide),
                    "Setter 接第二球後，可靠事件不誤開第三球觸球資格");

            secondSetter.recordBlock(redSide, secondTeam.quickAttacker);
            snapshot(13, 0, Packet.WorldSnapshot.from(secondSetter, 0))
                    .snapshot.rallyContacts.applyTo(secondClient);
            check(secondClient.hasBlocked(redSide) && secondClient.getHitCount(redSide) == 2,
                    "攔網使用記錄也隨即時快照校正，且攔網不加觸球次數");
            secondSetter.resetCounters();
            event(3, Packet.EventType.FLOW, Packet.CompactState.from(secondSetter))
                    .state.applyTo(secondClient);
            check(!secondClient.hasBlocked(redSide) && !secondClient.hasSetterTouched(redSide),
                    "可靠事件可完整還原重置後的攔網與 Setter 歷史");
        }
    }

    private static void testReliableEventsStayInOrder() throws Exception {
        Packet.CompactState state = Packet.CompactState.from(new GameModel());
        ReliableEventInbox inbox = new ReliableEventInbox();
        UdpCodec.Event first = event(1, Packet.EventType.AIR_SET_CONTACT, state);
        UdpCodec.Event second = event(2, Packet.EventType.RULE, state);
        UdpCodec.Event third = event(3, Packet.EventType.SCORE, state);
        inbox.offer(second);
        inbox.offer(third);
        check(inbox.pollNext() == null, "第二件先到時不跳過第一件");
        inbox.offer(first);
        check(inbox.pollNext() == first && inbox.pollNext() == second
                        && inbox.pollNext() == third,
                "空中舉球、違規、得分事件亂序到達仍按 ID 逐件處理");
        inbox.offer(first);
        check(inbox.pollNext() == null, "重送的事件不重複處理");

        byte[] abortBytes = UdpCodec.matchAborted(7, 4, GameServer.SYNC_TIMEOUT_MESSAGE);
        UdpCodec.MatchAborted aborted = (UdpCodec.MatchAborted) UdpCodec.decode(abortBytes, abortBytes.length);
        inbox.offer(aborted);
        check(inbox.pollNext() == aborted
                        && GameServer.SYNC_TIMEOUT_MESSAGE.equals(aborted.message),
                "中止通知延續事件順序並攜帶原因");
    }

    private static UdpCodec.Event event(int id, Packet.EventType type,
                                         Packet.CompactState state) throws Exception {
        byte[] bytes = UdpCodec.event(7, id, id, type, id, state);
        return (UdpCodec.Event) UdpCodec.decode(bytes, bytes.length);
    }

    private static void testServerKeepsUnacknowledgedEvents() {
        ServerPlayerSlot slot = new ServerPlayerSlot(true, 1, InetAddress.getLoopbackAddress(), 5001);
        Packet.CompactState state = Packet.CompactState.from(new GameModel());
        for (int id = 1; id <= 10; id++) {
            slot.addPendingEvent(new ReliableEvent(id, id, Packet.EventType.SCORE, id, state));
        }
        check(slot.pendingEventsSnapshot().length == 10, "超過原本 8 件上限仍不得默默丟棄");
        slot.acknowledgeEvent(10);
        check(slot.pendingEventsSnapshot().length == 9
                        && slot.pendingEventsSnapshot()[0].event.id == 1,
                "ACK 第 10 件不代表前 9 件已收到");
        check(slot.hasExpiredEvent(System.nanoTime() + 3_000_000_000L, 3_000_000_000L),
                "首件事件逾時可明確中止連線");
        for (int id = 1; id < 10; id++) {
            slot.acknowledgeEvent(id);
        }
        check(!slot.hasPendingEvents(), "逐件 ACK 後清空待確認佇列");
    }

    private static void testControlsStayInOrder() throws Exception {
        ServerPlayerSlot slot = new ServerPlayerSlot(true, 1, InetAddress.getLoopbackAddress(), 5001);
        slot.acceptControl(control(2, UdpCodec.ControlAction.CANCEL_RESET));
        check(slot.pollControl() == null, "控制指令第二件先到不得跳過第一件");
        slot.acceptControl(control(1, UdpCodec.ControlAction.RESET_REQUEST));
        check(slot.pollControl().action == UdpCodec.ControlAction.RESET_REQUEST
                        && slot.pollControl().action == UdpCodec.ControlAction.CANCEL_RESET,
                "重設與取消依發送順序執行");
        check(!slot.acceptControl(control(1, UdpCodec.ControlAction.RESET_REQUEST)),
                "控制指令重送不重複執行");

        byte[] bytes = UdpCodec.controlStatus(7, 9, 2, false, true);
        UdpCodec.ControlStatus status = (UdpCodec.ControlStatus) UdpCodec.decode(bytes, bytes.length);
        check(status.statusSequence == 9 && status.acknowledgedSequence == 2,
                "控制狀態保留自身序號及已確認指令序號");
    }

    private static UdpCodec.ControlFrame control(int sequence, UdpCodec.ControlAction action)
            throws Exception {
        byte[] bytes = UdpCodec.control(7, sequence, action);
        return (UdpCodec.ControlFrame) UdpCodec.decode(bytes, bytes.length);
    }

    private static void testMotionSnapshotKeepsAnimationAlive() {
        GameModel model = new GameModel();
        model.redTeam.setter.playSettingAnimation();
        Packet.PlayerState state = Packet.PlayerState.from(model.redTeam.setter);
        state.applyMotionTo(model.redTeam.setter);
        model.redTeam.setter.update(new TeamInput());
        check(model.redTeam.setter.getAction() == PlayerAction.SETTING,
                "逐 tick 位置校正不重置 Setter 動畫序列");
    }

    private static void testAuthoritativeAttackSwingSnapshot() {
        GameModel server = new GameModel();
        GameModel client = new GameModel();
        server.redTeam.wingSpiker.jumping = true;
        server.redTeam.wingSpiker.startAttackSwingAnimation();
        Packet.PlayerState.from(server.redTeam.wingSpiker)
                .applyMotionTo(client.redTeam.wingSpiker);
        check(client.redTeam.wingSpiker.getAction() == PlayerAction.ATTACK_SWING
                        && client.redTeam.wingSpiker.assetName.contains("attack"),
                "Client 不預播揮臂，但收到 Server 攻擊快照後會顯示");
    }

    private static void testMbSnapshotReconcilesActionAndAsset() {
        GameModel local = new GameModel();
        TeamInput block = new TeamInput();
        block.mbActionPressed = true;
        local.redTeam.quickAttacker.update(block);
        check(local.redTeam.quickAttacker.getAction() == PlayerAction.BLOCK,
                "本機 MB 預測為攔網");

        GameModel authoritative = new GameModel();
        TeamInput attack = new TeamInput();
        attack.mbActionPressed = true;
        attack.hasFirstRegularTouch = true;
        authoritative.redTeam.quickAttacker.update(attack);
        Packet.PlayerState state = Packet.PlayerState.from(authoritative.redTeam.quickAttacker);
        state.applyMotionTo(local.redTeam.quickAttacker);
        check(local.redTeam.quickAttacker.getAction() == PlayerAction.ATTACK_READY
                        && local.redTeam.quickAttacker.attackHitBox.enabled
                        && local.redTeam.quickAttacker.assetName.equals(state.assetName),
                "Server 改判 MB 攻擊時，本機圖片與攻擊框一起校正");
        local.redTeam.quickAttacker.update(new TeamInput());
        check(!local.redTeam.quickAttacker.assetName.contains("block"),
                "舊攔網動畫不會在下一幀覆蓋攻擊圖片");
    }

    private static void testAirSetInputAndSnapshotAnimation() {
        TeamInput input = new TeamInput();
        input.airSetModifier = true;
        check(Packet.decodeInput(Packet.encodeInput(input)).airSetModifier,
                "空中舉球方向修正鍵會傳到 Server");
        input.backLeft = true;
        input.backJump = true;
        TeamInput blueWorldInput = input.mirroredHorizontally();
        model.ControlInput decodedBlueInput = Packet.decodeInput(Packet.encodeInput(blueWorldInput));
        check(decodedBlueInput.airSetModifier && decodedBlueInput.backJump
                        && decodedBlueInput.backRight && !decodedBlueInput.backLeft,
                "藍方網路視角只翻轉水平移動，保留空中舉球與攻擊鍵");

        GameModel local = new GameModel();
        GameModel server = new GameModel();
        local.redTeam.backPlayer.assetName = "player 1 back.png";
        server.redTeam.backPlayer.applyNetworkAction(PlayerAction.DIVE, "player 1 dive2.png", 1);
        Packet.PlayerState.from(server.redTeam.backPlayer).applyMotionTo(local.redTeam.backPlayer);
        check(local.redTeam.backPlayer.getAction() == PlayerAction.DIVE
                        && local.redTeam.backPlayer.assetName.contains("dive"),
                "本機後排快照進入撲球時同步圖片");
        server.redTeam.backPlayer.applyNetworkAction(PlayerAction.DIVE, "player 1 dive3.png", 2);
        Packet.PlayerState.from(server.redTeam.backPlayer).applyMotionTo(local.redTeam.backPlayer);
        check(local.redTeam.backPlayer.assetName.equals("player 1 dive3.png"),
                "本機撲球動畫被校正後仍跟隨 Server 後續圖片");

        local.redTeam.wingSpiker.applyNetworkAction(PlayerAction.RUN_LOOP, "player 1 run1.png", 0);
        Packet.PlayerState.from(server.redTeam.wingSpiker).applyMotionTo(local.redTeam.wingSpiker);
        check(local.redTeam.wingSpiker.getAction() == PlayerAction.IDLE
                        && local.redTeam.wingSpiker.assetName.equals(server.redTeam.wingSpiker.assetName),
                "本機 WS 站定時不保留舊跑步圖片");
    }

    private static void testRemoteInterpolationStopsAfterBoundedExtrapolation() {
        GameModel model = new GameModel();
        model.blueTeam.wingSpiker.x = 700;
        RemotePlayerInterpolator interpolator = new RemotePlayerInterpolator();
        interpolator.observeAt(model.blueTeam.wingSpiker,
                Packet.PlayerState.from(model.blueTeam.wingSpiker), 10, 0);
        model.blueTeam.wingSpiker.x = 710;
        interpolator.observeAt(model.blueTeam.wingSpiker,
                Packet.PlayerState.from(model.blueTeam.wingSpiker), 11, 16_666_666L);
        double interpolated = interpolator.renderedXAt(model.blueTeam.wingSpiker, 41_666_665L);
        double held = interpolator.renderedXAt(model.blueTeam.wingSpiker, 2_000_000_000L);
        check(interpolated > 700 && interpolated < 710, "對手在相鄰快照間平滑插值");
        check(Math.abs(held - 770) < 0.01, "漏包只外推六 tick，之後不繼續猜測位置");
    }

    private static void testSnapshotDrivenVisualEffects() {
        GameModel client = new GameModel();
        client.ball.y = 400;
        client.syncNetworkVisualEffects(true, true);
        client.updateForNetworkPrediction(new TeamInput(), true);
        check(!client.spikeEffect.getTrailPoints().isEmpty(), "Server 軌跡旗標驅動 Client 純視覺軌跡");
        client.ball.y = model.GameConfig.FLOOR_Y - client.ball.radius;
        client.syncNetworkVisualEffects(false, true);
        check(!client.spikeEffect.isSpikeTrailActive()
                        && client.spikeEffect.getSmokeParticles().isEmpty(),
                "僅快照到地板或軌跡關閉不能提前產生煙霧");
    }

    private static void testConfirmedBlockTouchHints() throws Exception {
        GameModel authoritative = new GameModel();
        authoritative.getServeHandler().setWaitingForServe(false);
        authoritative.spikeEffect.startSpikeTrail(true);
        authoritative.recordBlock(true, authoritative.redTeam.quickAttacker);
        authoritative.recordBlock(false, authoritative.blueTeam.quickAttacker);
        GameModel model = new GameModel();
        MemoryTransport transport = new MemoryTransport();
        try (GameClient client = new GameClient(model, "memory", transport)) {
            byte[] welcome = UdpCodec.welcome(transport.clientNonce, 7, true, 0, Packet.CompactState.from(authoritative));
            transport.offer(UdpCodec.decode(welcome, welcome.length));
            pumpUntil(client, () -> client.getConnectionMessage().contains("等待"));
            model.syncNetworkVisualEffects(true, true);
            model.spikeEffect.addTrailPoint(model.ball.x, model.ball.y);
            check(!model.blockTouchEffect.isVisible(true) && !model.blockTouchEffect.isVisible(false),
                    "沒有可靠攔網事件前不預先顯示提示");
            byte[] redBytes = UdpCodec.event(7, 1, 1, Packet.EventType.RED_BLOCK_CONTACT, 0,
                    Packet.CompactState.from(authoritative));
            byte[] blueBytes = UdpCodec.event(7, 2, 1, Packet.EventType.BLUE_BLOCK_CONTACT, 0,
                    Packet.CompactState.from(authoritative));
            var red = UdpCodec.decode(redBytes, redBytes.length);
            var blue = UdpCodec.decode(blueBytes, blueBytes.length);
            transport.offer(blue);
            transport.offer(red);
            pumpUntil(client, () -> model.blockTouchEffect.isVisible(true) && model.blockTouchEffect.isVisible(false));
            check(model.spikeEffect.isSpikeTrailActive() && !model.spikeEffect.getTrailPoints().isEmpty(),
                    "兩隊提示可靠且依序處理，攔網事件不清除軌跡");
            for (int i = 0; i < BlockTouchEffect.DURATION_FRAMES; i++) model.blockTouchEffect.beginFrame();
            int acknowledged = transport.eventAckCount();
            transport.offer(red);
            transport.offer(blue);
            pumpUntil(client, () -> transport.eventAckCount() >= acknowledged + 2);
            check(!model.blockTouchEffect.isVisible(true) && !model.blockTouchEffect.isVisible(false),
                    "重送的攔網事件不重新播放已結束的提示");
        }
    }

    private static void testNewRulesAndConfirmedLanding() throws Exception {
        GameModel server = new GameModel();
        server.redAttackLocked = true;
        server.blueAttackLocked = true;
        server.netFlashFrames = 19;
        Packet.WorldSnapshot decoded = snapshot(20, 0, Packet.WorldSnapshot.from(server, 0)).snapshot;
        GameModel client = new GameModel();
        decoded.rallyContacts.applyTo(client);
        check(client.redAttackLocked && client.blueAttackLocked && decoded.netFlashFrames == 19,
                "每 tick 快照包含兩隊扣球鎖定與碰網閃爍");

        server.landingSmokeThisFrame = true;
        server.ball.x = 321;
        byte[] bytes = UdpCodec.event(7, 1, 20, Packet.EventType.LANDING, 0,
                Packet.CompactState.from(server));
        UdpCodec.Event landing = (UdpCodec.Event) UdpCodec.decode(bytes, bytes.length);
        check(landing.state.landingSmoke && landing.state.netFlashFrames == 19,
                "可靠事件包含落地煙霧確認與網子閃爍狀態");
        MemoryTransport transport = new MemoryTransport();
        try (GameClient connection = new GameClient(client, "memory", transport)) {
            check(client.spikeEffect.getSmokeParticles().isEmpty(), "事件前沒有提前煙霧");
            byte[] welcome = UdpCodec.welcome(transport.clientNonce, 7, true, 0, Packet.CompactState.from(new GameModel()));
            transport.offer(UdpCodec.decode(welcome, welcome.length));
            transport.offer(landing);
            pumpUntil(connection, () -> !client.spikeEffect.getSmokeParticles().isEmpty());
            check(!client.spikeEffect.getSmokeParticles().isEmpty(),
                    "即使快照先關閉軌跡，收到 LANDING 確認仍會播放煙霧");
            client.spikeEffect.clear();
            server.landingSmokeThisFrame = false;
            bytes = UdpCodec.event(7, 2, 21, Packet.EventType.LANDING, 0, Packet.CompactState.from(server));
            transport.offer((UdpCodec.Event) UdpCodec.decode(bytes, bytes.length));
            pumpUntil(connection, () -> transport.eventAckCount() == 2);
            check(client.spikeEffect.getSmokeParticles().isEmpty(), "無扣球軌跡的落地不產生煙霧");
        }
    }

    private static void testLocalLoopback() throws Exception {
        GameServer server = new GameServer("127.0.0.1", 0);
        int serverPort = server.getBoundPort();
        Thread serverThread = new Thread(server::run, "network-sync-test-server");
        serverThread.start();
        GameModel redModel = new GameModel();
        GameModel blueModel = new GameModel();
        try (GameClient red = new GameClient(redModel, "127.0.0.1",
                     new UdpClientTransport("127.0.0.1", server.getBoundPort()));
             GameClient blue = new GameClient(blueModel, "127.0.0.1",
                     new UdpClientTransport("127.0.0.1", server.getBoundPort()))) {
            TeamInput idle = new TeamInput();
            long deadline = System.nanoTime() + 3_000_000_000L;
            while ((!red.isConnected() || !blue.isConnected()) && System.nanoTime() < deadline) {
                red.update(idle, false, false);
                blue.update(idle, false, false);
                Thread.sleep(17);
            }
            check(red.isConnected() && blue.isConnected(), "本機兩端可連線並接收對方輸入");
            check(!red.isBluePerspective() && blue.isBluePerspective(), "本機測試紅藍兩端分配正確");

            GameModel authoritativeMb = new GameModel();
            TeamInput mbAttack = new TeamInput();
            mbAttack.mbActionPressed = true;
            mbAttack.hasFirstRegularTouch = true;
            authoritativeMb.blueTeam.quickAttacker.update(mbAttack);
            Packet.PlayerState.from(authoritativeMb.blueTeam.quickAttacker)
                    .applyMotionTo(redModel.blueTeam.quickAttacker);
            check(redModel.blueTeam.quickAttacker.attackHitBox.enabled
                            && red.getRenderedPlayerAsset(redModel.blueTeam.quickAttacker)
                            .equals(authoritativeMb.blueTeam.quickAttacker.assetName),
                    "對手 MB 的圖片直接對應 Server 攻擊框，不顯示舊攔網圖片");

            double serverBallX = blueModel.ball.x;
            redModel.ball.x += 120;
            for (int tick = 0; tick < 5; tick++) {
                red.update(idle, false, false);
                blue.update(idle, false, false);
                Thread.sleep(17);
            }
            check(Math.abs(redModel.ball.x - serverBallX) < 0.01,
                    "沒有可靠事件時，球仍逐 tick 接受 Server 快照");

            redModel.recordHit(true, redModel.redTeam.backPlayer);
            redModel.recordBlock(true, redModel.redTeam.quickAttacker);
            check(redModel.getHitCount(true) == 1 && redModel.hasBlocked(true),
                    "先製造 Client 本地觸球歷史偏差");
            for (int tick = 0; tick < 5; tick++) {
                red.update(idle, false, false);
                blue.update(idle, false, false);
                Thread.sleep(17);
            }
            check(redModel.getHitCount(true) == 0 && !redModel.hasBlocked(true),
                    "沒有可靠事件時，Client 的觸球次數與攔網歷史仍由 Server 快照校正");

            double serverBallY = blueModel.ball.y;
            double serverBallRotation = blueModel.ball.rotationDegrees;
            redModel.ball.x += 10;
            redModel.ball.y += 7;
            redModel.ball.rotationDegrees += 25;
            boolean smallCorrectionReceived = false;
            for (int tick = 0; tick < 10; tick++) {
                red.update(idle, false, false);
                blue.update(idle, false, false);
                if (Math.abs(redModel.ball.x - serverBallX) < 0.01
                        && Math.abs(redModel.ball.y - serverBallY) < 0.01
                        && Math.abs(redModel.ball.rotationDegrees - serverBallRotation) < 0.01) {
                    view.RenderFrame frame = view.RenderFrame.capture(redModel, red);
                    check(frame.ball().x() == redModel.ball.x
                                    && frame.ball().y() == redModel.ball.y
                                    && frame.ball().rotationDegrees() == redModel.ball.rotationDegrees,
                            "球心與旋轉角度在收到 Server 快照後立即顯示，不保留平滑偏移");
                    smallCorrectionReceived = true;
                    break;
                }
                Thread.sleep(17);
            }
            check(smallCorrectionReceived, "小幅球心與旋轉誤差仍能收到 Server 快照校正");

            double start = blueModel.blueTeam.backPlayer.x;
            TeamInput move = new TeamInput();
            move.backRight = true;
            for (int tick = 0; tick < 30; tick++) {
                red.update(idle, false, false);
                blue.update(move, false, false);
                Thread.sleep(17);
            }
            check(Math.abs(blueModel.blueTeam.backPlayer.x - start) > 1,
                    "本地按鍵仍立即移動球員");
            check(Math.abs(redModel.blueTeam.backPlayer.x - blueModel.blueTeam.backPlayer.x) < 30,
                    "對方球員由 Server 每 tick 快照校正");

            double wingStart = redModel.blueTeam.wingSpiker.x;
            TeamInput wingAction = new TeamInput();
            wingAction.wingActionPressed = true;
            Set<String> observedAssets = new HashSet<>();
            for (int tick = 0; tick < 12; tick++) {
                red.update(idle, false, false);
                blue.update(tick == 0 ? wingAction : idle, false, false);
                observedAssets.add(red.getRenderedPlayerAsset(redModel.blueTeam.wingSpiker));
                Thread.sleep(17);
            }
            check(Math.abs(redModel.blueTeam.wingSpiker.x - wingStart) > 20,
                    "沒有可靠事件時，對手 WS 撲球位置仍由快照更新");
            check(observedAssets.contains("player 2 dive1.png")
                            && observedAssets.contains("player 2 dive2.png"),
                    "第一球前對手 WS 仍顯示 Server 的撲球動畫");

            TeamInput heldServe = new TeamInput();
            heldServe.servePressed = true;
            heldServe.backJump = true;
            heldServe.backDive = true;
            long serveDeadline = System.nanoTime() + 1_000_000_000L;
            while (redModel.getServeHandler().getState() != ServeState.IN_PLAY
                    && System.nanoTime() < serveDeadline) {
                red.update(heldServe, false, false);
                blue.update(idle, false, false);
                Thread.sleep(17);
            }
            check(redModel.getServeHandler().getState() == ServeState.IN_PLAY,
                    "連線 Client 收到直接進入 IN_PLAY 的發球事件");
            for (int tick = 0; tick < 5; tick++) {
                red.update(heldServe, false, false);
                blue.update(idle, false, false);
                Thread.sleep(17);
            }
            check(redModel.redTeam.backPlayer.getAction() != PlayerAction.DIVE,
                    "連線發球鍵持續按住時後排不誤撲");
            red.update(idle, false, false);
            blue.update(idle, false, false);
            Thread.sleep(17);
            red.update(heldServe, false, false);
            blue.update(idle, false, false);
            check(redModel.redTeam.backPlayer.getAction() == PlayerAction.DIVE,
                    "連線發球鍵放開後重新按下才撲球");
        } finally {
            server.close();
            serverThread.join(4_000);
            check(!serverThread.isAlive(), "Server 可正常結束");
            try (var probe = new java.net.DatagramSocket(serverPort)) {
                check(probe.getLocalPort() == serverPort, "對局結束後實際釋放 Server 連接埠");
            }
        }
    }

    private static void testServerCloseBeforeRun() throws Exception {
        GameServer server = new GameServer("127.0.0.1", 0);
        int port = server.getBoundPort();
        server.close();
        server.close();
        server.run();
        try (var probe = new java.net.DatagramSocket(port)) {
            check(probe.getLocalPort() == port, "尚未 run 就 close 也釋放 Server socket，不能再次啟動");
        }
    }

    private static void awaitMatchWorkerShutdown() throws Exception {
        long deadline = System.nanoTime() + 4_000_000_000L;
        boolean alive;
        do {
            alive = Thread.getAllStackTraces().keySet().stream()
                    .anyMatch(thread -> thread.isAlive() && thread.getName().startsWith("haikyuu-udp-"));
            if (alive) Thread.sleep(5);
        } while (alive && System.nanoTime() < deadline);
        check(!alive, "Client／Server 接收與重送執行緒在關閉期限內結束");
    }

    private static void testDiagnosticFailureDisablesQueue() throws Exception {
        var messages = new java.util.concurrent.atomic.AtomicInteger();
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        DiagnosticLog.Sink failedWriter = new DiagnosticLog.Sink() {
            @Override public void write(String block) throws java.io.IOException {
                throw new java.io.IOException("test failure");
            }
            @Override public void close() { closed.set(true); }
        };
        try (DiagnosticLog log = new DiagnosticLog(failedWriter,
                message -> messages.incrementAndGet(), new TimingStats(Mode.SUMMARY, System.nanoTime()))) {
            log.record("fail");
            long deadline = System.nanoTime() + 2_000_000_000L;
            while (log.isAvailable() && System.nanoTime() < deadline) Thread.sleep(1);
            check(!log.isAvailable() && closed.get(), "寫入失敗後停用且關閉 writer");
            for (int i = 0; i < 10_000; i++) log.record("ignored");
            check(messages.get() == 1, "停用後不累積佇列或反覆輸出滿載訊息");
        }
    }

    private static void testInvalidPacketsAreRejected() throws Exception {
        byte[] control = UdpCodec.control(1, 1, UdpCodec.ControlAction.RESET_REQUEST);
        control[control.length - 1] = 127;
        check(UdpCodec.decode(control, control.length) == null, "無效控制不替代為取消重設");
        byte[] event = UdpCodec.event(1, 1, 1, Packet.EventType.SCORE, 0, Packet.CompactState.from(new GameModel()));
        // header(7) + token(8) + eventId(4) + tick(4) 後是事件列舉。
        event[7 + 8 + 4 + 4] = 127;
        check(UdpCodec.decode(event, event.length) == null, "無效事件不替代為得分");
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            GameModel model = new GameModel();
            model.ball.x = invalid;
            byte[] data = UdpCodec.worldSnapshot(1, 1, 1, Packet.WorldSnapshot.from(model, 0));
            check(UdpCodec.decode(data, data.length) == null, "拒絕非有限球座標");
            model = new GameModel();
            model.redTeam.setter.vy = invalid;
            data = UdpCodec.worldSnapshot(1, 1, 1, Packet.WorldSnapshot.from(model, 0));
            check(UdpCodec.decode(data, data.length) == null, "拒絕非有限角色速度");
        }
        GameModel model = new GameModel();
        Packet.WorldSnapshot valid = Packet.WorldSnapshot.from(model, 0);
        Packet.WorldSnapshot incomplete = new Packet.WorldSnapshot(valid.ball,
                new Packet.TeamState(new Packet.PlayerState[0]), valid.blueTeam,
                valid.rallyContacts, 0, false, false, 0);
        byte[] data = UdpCodec.worldSnapshot(1, 1, 1, incomplete);
        check(UdpCodec.decode(data, data.length) == null, "拒絕不完整隊伍，不能留下舊玩家狀態");
        check(Double.isNaN(snapshot(1, 0, valid).snapshot.redTeam.players.get(0).jumpStartCenterX),
                "沒有起跳時允許專屬的 NaN 標記");
    }

    private static void testResetClearsConfirmedEffects() throws Exception {
        GameModel model = new GameModel();
        MemoryTransport transport = new MemoryTransport();
        try (GameClient client = new GameClient(model, "memory", transport)) {
            byte[] welcome = UdpCodec.welcome(transport.clientNonce, 7, true, 0, Packet.CompactState.from(new GameModel()));
            transport.offer(UdpCodec.decode(welcome, welcome.length));
            pumpUntil(client, () -> client.getConnectionMessage().contains("等待"));
            model.spikeEffect.startSpikeTrail(true);
            model.spikeEffect.addTrailPoint(300, 400);
            model.spikeEffect.spawnSmoke(300, 600);
            model.blockTouchEffect.show(true);
            model.blockTouchEffect.show(false);
            byte[] reset = UdpCodec.event(7, 1, 1, Packet.EventType.RESET, 0, Packet.CompactState.from(new GameModel()));
            transport.offer(UdpCodec.decode(reset, reset.length));
            pumpUntil(client, () -> transport.eventAckCount() == 1);
            check(model.spikeEffect.getSmokeParticles().isEmpty() && model.spikeEffect.getTrailPoints().isEmpty()
                            && !model.spikeEffect.isSpikeTrailActive()
                            && !model.blockTouchEffect.isVisible(true) && !model.blockTouchEffect.isVisible(false),
                    "整場 RESET 清除舊煙霧、軌跡與攔網提示");
        }
    }

    private static void testConnectionTimeouts() throws Exception {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        MemoryTransport transport = new MemoryTransport();
        try (GameClient client = new GameClient(new GameModel(), "memory", transport, clock::get)) {
            clock.set(3_000_000_001L);
            client.update(new TeamInput(), false, false);
            check(client.isSessionEnded() && transport.isClosed(), "未收到 WELCOME 時也會逾時並清理資源");
        }
        clock.set(0);
        transport = new MemoryTransport();
        try (GameClient client = new GameClient(new GameModel(), "memory", transport, clock::get)) {
            byte[] welcome = UdpCodec.welcome(transport.clientNonce, 7, true, 0, Packet.CompactState.from(new GameModel()));
            transport.offer(UdpCodec.decode(welcome, welcome.length));
            pumpUntil(client, () -> client.getConnectionMessage().contains("等待"));
            for (int second = 1; second <= 6; second++) {
                clock.set(second * 1_000_000_000L);
                boolean resetConfirmed = second % 2 == 1;
                byte[] status = UdpCodec.controlStatus(7, second, 0, resetConfirmed, false);
                transport.offer(UdpCodec.decode(status, status.length));
                pumpUntil(client, () -> (client.getResetMessage() != null) == resetConfirmed);
                check(!client.isSessionEnded(), "Server 持續回應時可等待另一位玩家");
            }
            clock.addAndGet(3_000_000_001L);
            client.update(new TeamInput(), false, false);
            check(client.isSessionEnded() && transport.isClosed(), "等待另一位玩家時 Server 失聯仍會逾時");
        }
    }

    private static void testClientInitializationFailureClosesTransport() {
        MemoryTransport transport = new MemoryTransport();
        transport.failWrites = true;
        try (GameClient client = new GameClient(new GameModel(), "memory", transport)) {
            check(client.isSessionEnded() && transport.isClosed(), "初始 HELLO 傳送失敗會中止並釋放資源");
        }
    }

    private static void testCloseAfterRemoteAbort() throws Exception {
        MemoryTransport transport = new MemoryTransport();
        GameClient client = new GameClient(new GameModel(), "memory", transport);
        try {
            byte[] welcome = UdpCodec.welcome(transport.clientNonce, 7, true, 0, Packet.CompactState.from(new GameModel()));
            transport.offer(UdpCodec.decode(welcome, welcome.length));
            byte[] abort = UdpCodec.matchAborted(7, 1, "測試中止");
            transport.offer(UdpCodec.decode(abort, abort.length));
            pumpUntil(client, client::isSessionEnded);
            client.close();
            client.close();
            check(transport.isClosed(), "收到中止後 close 仍關閉接收資源，且可重複呼叫");
            check(client.getConnectionMessage().equals("測試中止"), "關閉不覆蓋原始中止原因");
        } finally {
            client.close();
        }
    }

    private static void pumpUntil(GameClient client, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            client.update(new TeamInput(), false, false);
            Thread.sleep(1);
        }
        check(condition.getAsBoolean(), "Client 在期限內處理注入的資料");
    }

    private static void testSnapshotArrivalAndApplyTiming() {
        var timing = new TimingStats(Mode.SUMMARY, 0);
        timing.received(1, 100, 1_000_000);
        timing.applied(1, 100, 1_000_000, 5_000_000);
        timing.received(2, 101, 17_000_000);
        timing.received(3, 102, 34_000_000);
        timing.applied(3, 102, 34_000_000, 100_000_000);
        timing.applied(3, 102, 34_000_000, 150_000_000);
        String first = timing.take(151_000_000).format(false);
        check(first.contains("snapshot receive gap count=2") && first.contains("maxMs=17.00 slow=0"),
                "收包正常，不能將更新延遲誤報成收包間隔");
        check(first.contains("snapshot apply gap count=1 avgMs=95.00")
                        && first.contains("maxMs=66.00 slow=1 peakSequence=3 serverTick=102"),
                "套用間隔與等待分開，重套同一份位置不重設時間");
        timing.received(4, 103, 200_000_000);
        timing.applied(4, 103, 200_000_000, 201_000_000);
        String next = timing.take(300_000_000).format(false);
        check(next.contains("snapshot receive gap count=1 avgMs=166.00")
                        && next.contains("snapshot apply gap count=1 avgMs=101.00"),
                "跨摘要仍保留真正的收包與套用間隔");
        timing.received(5, 104, 5_100_000_000L);
        timing.applied(5, 104, 5_100_000_000L, 5_101_000_000L);
        check(timing.take(5_200_000_000L).format(true).contains("received=5 applied=4"),
                "累計數量保留 latest-only 合併差異");
        timing.received(8, 107, 5_210_000_000L);
        timing.received(7, 106, 5_220_000_000L);
        timing.received(8, 107, 5_230_000_000L);
        check(timing.take(6_230_000_000L).format(false).contains(
                "sequenceGaps=2 outOfOrder=1 repeatedHighest=1 receiveAgeMs=1000.00"),
                "跳號、較舊序號與重複最高序號分開統計");
        check(timing.take(7_230_000_000L).format(false).contains("receiveAgeMs=2000.00"),
                "沒有下一個封包仍可看出中斷時間");
    }

    private static Path diagnosticTestRoot() throws Exception {
        return Files.createTempDirectory(Files.createDirectories(Path.of("build")), "timing-test-");
    }

    private static void testDiagnosticOutput() throws Exception {
        Path root = diagnosticTestRoot();
        Path config = root.resolve("diagnostics.properties");
        Path logs = root.resolve("diagnostics");
        check(TimingDiagnostics.readMode(config, "host") == Mode.SUMMARY
                && TimingDiagnostics.readMode(config, "server") == Mode.SUMMARY
                && TimingDiagnostics.readMode(config, "ai") == Mode.OFF, "各模式的診斷預設值");
        TimingDiagnostics.start(root, "local");
        check(TimingDiagnostics.stats() == null && !Files.exists(logs), "OFF 不建立診斷檔");
        Files.writeString(config, "\uFEFFlocal=DETAILED\nnetwork=OFF\n");
        check(TimingDiagnostics.readMode(config, "client") == Mode.OFF, "可關閉網路診斷");
        try {
            TimingDiagnostics.start(root, "ai");
            check(TimingDiagnostics.beginDetail() != 0, "本地可手動開啟詳細診斷");
            for (int i = 1; i <= 20; i++) TimingDiagnostics.sample(Metric.PAINT, i * 1_000_000L);
            long tickNanos = 1_000_000_000L / model.GameConfig.TICKS_PER_SECOND;
            TimingDiagnostics.sample(Metric.PAINT_GAP, tickNanos + 1);
            TimingDiagnostics.sample(Metric.PAINT_GAP, tickNanos * 2);
            TimingDiagnostics.record("test event");
        } finally {
            TimingDiagnostics.close();
            TimingDiagnostics.close();
        }
        String output;
        try (var files = Files.newDirectoryStream(logs, "timing-ai-*.log")) {
            output = Files.readString(files.iterator().next());
        }
        check(output.contains("test event") && output.contains("final seconds=")
                        && output.contains("paintFPS=") && output.contains("paints=20")
                        && output.contains("paint count=20 avgMs=10.50 p95Ms=19.00 maxMs=20.00")
                        && output.indexOf("paint count=") == output.lastIndexOf("paint count="),
                "相同項目合併，P95 採最近秩，關閉時排清事件與摘要");
        check(output.lines().anyMatch(line -> line.contains("paint gap count=2") && line.endsWith("slow=1")),
                "略高於一幀的排程誤差不算長間隔，跨兩幀則計入");
        Files.writeString(config, "network=SUMMARY\n");
        try {
            TimingDiagnostics.start(root, "client");
            check(TimingDiagnostics.beginDetail() == 0 && TimingDiagnostics.begin() != 0, "摘要跳過詳細計時");
            var clock = new java.util.concurrent.atomic.AtomicLong();
            try (GameClient client = new GameClient(new GameModel(), "memory", new MemoryTransport(), clock::get)) {
                clock.set(500_000_000L);
                client.update(new TeamInput(), false, false);
            }
        } finally {
            TimingDiagnostics.close();
        }
        try (var files = Files.newDirectoryStream(logs, "timing-client-*.log")) {
            String clientLog = Files.readString(files.iterator().next());
            check(clientLog.contains("HELLO_RETRY=1") && !clientLog.contains("memory"),
                    "重送統計排除首次發送及端點");
        }
        check(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("haikyuu-timing-log")
                && t.isAlive()), "診斷執行緒已結束");
    }

    private static void testDiagnosticRotation() throws Exception {
        Path root = diagnosticTestRoot();
        Path unrelated = root.resolve("timing-client-20261201-010000-" + java.util.UUID.randomUUID() + ".log");
        Files.writeString(unrelated, "keep this");
        String block = "測".repeat(100);
        try (var active = new DiagnosticFiles(root, "host", Mode.SUMMARY, 520, 1040);
             var rotating = new DiagnosticFiles(root, "client", Mode.SUMMARY, 520, 1040)) {
            active.write(block);
            for (int i = 0; i < 5; i++) rotating.write(block + i);
            long total = 0;
            int count = 0;
            try (var files = Files.newDirectoryStream(root, "timing-*.log")) {
                for (Path file : files) {
                    if (file.equals(unrelated)) continue;
                    long bytes = Files.size(file);
                    String log = Files.readString(file);
                    check(bytes <= 520 && log.contains("schema=3") && log.contains(block), "按 UTF-8 位元組輪替並重寫檔頭");
                    check(log.contains("role=host") || log.contains(block + 4), "保護寫入中的舊檔，保留最新紀錄");
                    total += bytes;
                    count++;
                }
            }
            check(count == 2 && total <= 1040 && Files.readString(unrelated).equals("keep this"),
                    "僅清理遊戲產生的已關閉檔案");
        }
    }

    private static void testDiagnosticBacklog() throws Exception {
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var output = new StringBuilder();
        var sink = new DiagnosticLog.Sink() {
            public void write(String block) throws java.io.IOException {
                started.countDown();
                try {
                    if (!release.await(3, java.util.concurrent.TimeUnit.SECONDS)) throw new java.io.IOException("test timeout");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException(e);
                }
                output.append(block);
            }
            public void close() {}
        };
        try (var log = new DiagnosticLog(sink, System.err::println, new TimingStats(Mode.SUMMARY, System.nanoTime()))) {
            check(started.await(2, java.util.concurrent.TimeUnit.SECONDS), "啟動背景寫入");
            for (int i = 0; i < 10_000; i++) log.record("event");
            release.countDown();
        }
        check(output.toString().contains("droppedEvents=") && output.toString().contains("final seconds="),
                "滿載不等待磁碟，統計捨棄數量並完成收尾");
    }

    /** 不建立 socket；保留阻塞接收、封包編碼及關閉解除阻塞的實際傳輸語意。 */
    private static final class MemoryTransport implements ClientTransport {
        private final Deque<UdpCodec.Decoded> incoming = new ArrayDeque<>();
        private boolean closed;
        private int acknowledgements;
        private long clientNonce;
        private boolean failWrites;

        synchronized void offer(UdpCodec.Decoded packet) {
            incoming.addLast(packet);
            notifyAll();
        }

        synchronized int eventAckCount() {
            return acknowledgements;
        }

        @Override
        public synchronized void send(byte[] data) throws java.io.IOException {
            if (closed || failWrites) throw new SocketException("test send failure");
            if (UdpCodec.decode(data, data.length) instanceof UdpCodec.EventAck) acknowledgements++;
            if (UdpCodec.decode(data, data.length) instanceof UdpCodec.Hello hello) clientNonce = hello.clientNonce;
        }

        @Override
        public synchronized ClientTransport.Received receive() throws SocketException {
            while (incoming.isEmpty() && !closed) {
                try {
                    wait();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new SocketException("interrupted");
                }
            }
            if (closed) throw new SocketException("closed");
            return new ClientTransport.Received(incoming.removeFirst(), System.nanoTime());
        }

        @Override
        public synchronized boolean isClosed() {
            return closed;
        }

        @Override
        public synchronized void close() {
            closed = true;
            notifyAll();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
