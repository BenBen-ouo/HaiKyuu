/*
純 UDP Client。
Client 只預測本機球員；球與對手依 Server 快照，可靠事件依序同步裁決。
*/
package network;

import java.io.IOException;
import java.net.SocketException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import model.GameModel;
import model.ControlInput;
import model.player.Player;
import model.player.QuickAttacker;
import model.player.Team;

public final class GameClient implements NetworkView {
    private static final long HELLO_INTERVAL_NANOS = 250_000_000L;
    private static final long CONTROL_RESEND_INTERVAL_NANOS = 60_000_000L;
    private static final long CONTROL_ACK_TIMEOUT_NANOS = 3_000_000_000L;
    private static final long INPUT_HEARTBEAT_NANOS = 40_000_000L; // 25 Hz
    private static final long SERVER_TIMEOUT_NANOS = 3_000_000_000L;
    private static final long TERMINATION_ACK_GRACE_NANOS = 2_000_000_000L;

    private final GameModel renderModel;
    private final String hostIp;
    private final ClientTransport transport;
    private final long clientNonce = ThreadLocalRandom.current().nextLong();
    private final LongSupplier nanoTime;
    private final long connectionStartedNanos;
    private final ConcurrentLinkedQueue<UdpCodec.Decoded> incoming = new ConcurrentLinkedQueue<>();
    private record ReceivedWorld(UdpCodec.WorldSnapshotFrame frame, long arrivedAtNanos) {}
    private final AtomicReference<ReceivedWorld> latestWorldSnapshot = new AtomicReference<>();
    private final AtomicReference<String> receiveFailure = new AtomicReference<>();
    private final Thread receiveThread;
    private final ScheduledExecutorService controlRetryExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "haikyuu-udp-control-retry");
        thread.setDaemon(true);
        return thread;
    });
    private final Object pendingControlsLock = new Object();
    private final Deque<PendingControl> pendingControls = new ArrayDeque<>();
    private final ReliableEventInbox reliableEvents = new ReliableEventInbox();
    private final WorldSnapshotInbox snapshotInbox = new WorldSnapshotInbox();
    private UdpCodec.WorldSnapshotFrame lastAppliedWorldSnapshot;

    private volatile boolean assigned;
    private volatile boolean redSide;
    private volatile long sessionToken;
    private volatile boolean sessionEnded;
    private volatile String endMessage = "";
    private volatile String pendingAbortMessage;
    private volatile long lastServerPacketNanos;

    private int inputSequence;
    private int controlSequence;
    private int lastControlStatusSequence;
    private int lastInputMask = Integer.MIN_VALUE;
    private boolean receivedFirstWorldSnapshot;
    private int lastCollisionRevision;
    private boolean redResetConfirmed;
    private boolean blueResetConfirmed;
    private boolean previousRestartDown;
    private boolean previousCancelDown;
    private long lastHelloNanos;
    private long lastInputSendNanos;
    private long terminationAckUntilNanos;

    private static final double SPIKE_TRAIL_CLEAR_DISTANCE = 80.0;
    private final PlayerRenderCorrection playerRenderCorrection = new PlayerRenderCorrection();
    private final RemotePlayerInterpolator remotePlayerInterpolator = new RemotePlayerInterpolator();

    public GameClient(GameModel renderModel, String hostIp) throws IOException {
        this(renderModel, hostIp, new UdpClientTransport(hostIp, GameServer.UDP_PORT));
    }

    GameClient(GameModel renderModel, String hostIp, ClientTransport transport) {
        this(renderModel, hostIp, transport, System::nanoTime);
    }

    GameClient(GameModel renderModel, String hostIp, ClientTransport transport, LongSupplier nanoTime) {
        this.renderModel = renderModel;
        this.hostIp = hostIp;
        this.transport = transport;
        this.nanoTime = nanoTime;
        this.connectionStartedNanos = nanoTime.getAsLong();

        receiveThread = new Thread(this::receiveLoop, "haikyuu-udp-client-receive");
        receiveThread.setDaemon(true);
        receiveThread.start();
        controlRetryExecutor.scheduleAtFixedRate(this::retryPendingControls, 10, 10, TimeUnit.MILLISECONDS);
        sendHello();
    }

    public void update(ControlInput keyboardInput, boolean restartDown, boolean cancelResetDown) {
        drainIncoming();

        if (sessionEnded) {
            closeAfterTerminationAckGrace();
            return;
        }

        String failure = receiveFailure.getAndSet(null);
        if (failure != null) {
            endLocally("網路接收失敗，連線已中止：" + failure);
            return;
        }

        if (!assigned) {
            if (nanoTime.getAsLong() - connectionStartedNanos > SERVER_TIMEOUT_NANOS) {
                TimingDiagnostics.record("connect timeout");
                endLocally("連線建立逾時，請確認主機位址與 Server 狀態。");
                return;
            }
            resendHelloIfNeeded();
            return;
        }

        if (receivedFirstWorldSnapshot) {
            processControls(restartDown, cancelResetDown);
        } else {
            previousRestartDown = restartDown;
            previousCancelDown = cancelResetDown;
        }

        ControlInput localInput = toWorldInput(keyboardInput);
        sendInputIfNeeded(localInput);

        if (receivedFirstWorldSnapshot) {
            renderModel.updateForNetworkPrediction(localInput, redSide);
        }

        playerRenderCorrection.advance();

        if (nanoTime.getAsLong() - lastServerPacketNanos > SERVER_TIMEOUT_NANOS) {
            TimingDiagnostics.record("server timeout");
            endLocally(pendingAbortMessage != null
                    ? pendingAbortMessage : GameServer.CLIENT_TIMEOUT_MESSAGE);
        }
    }

    private void receiveLoop() {
        while (!transport.isClosed()) {
            try {
                ClientTransport.Received received = transport.receive();
                UdpCodec.Decoded decoded = received.decoded();
                if (decoded instanceof UdpCodec.WorldSnapshotFrame snapshot) {
                    TimingStats stats = TimingDiagnostics.stats();
                    if (stats != null && isOwnToken(snapshot.token)) {
                        stats.received(snapshot.snapshotSequence, snapshot.serverTick, received.arrivedAtNanos());
                    }
                    // 即時快照只需要最新一份，避免畫面停頓後逐一補跑舊位置。
                    latestWorldSnapshot.accumulateAndGet(new ReceivedWorld(snapshot, received.arrivedAtNanos()),
                            (current, newest) -> current == null
                                    || newest.frame().snapshotSequence > current.frame().snapshotSequence ? newest : current);
                } else if (decoded != null) {
                    incoming.offer(decoded);
                }
            } catch (SocketException exception) {
                if (!transport.isClosed()) {
                    receiveFailure.compareAndSet(null, exception.getMessage());
                }
                return;
            } catch (IOException exception) {
                if (!sessionEnded) {
                    receiveFailure.compareAndSet(null, exception.getMessage());
                }
                return;
            }
        }
    }

    private void drainIncoming() {
        UdpCodec.Decoded decoded;
        while ((decoded = incoming.poll()) != null) {
            if (decoded instanceof UdpCodec.Welcome welcome) {
                if (!sessionEnded) {
                    handleWelcome(welcome);
                }
            } else if (decoded instanceof UdpCodec.Event event) {
                if (isOwnToken(event.token)) {
                    sendEventAck(event.eventId);
                    if (!sessionEnded) {
                        reliableEvents.offer(event);
                        applyReadyEvents();
                    }
                    markServerPacketReceived();
                }
            } else if (decoded instanceof UdpCodec.ControlStatus status) {
                if (!sessionEnded && isOwnToken(status.token)
                        && status.statusSequence > lastControlStatusSequence) {
                    lastControlStatusSequence = status.statusSequence;
                    redResetConfirmed = status.redResetConfirmed;
                    blueResetConfirmed = status.blueResetConfirmed;
                    synchronized (pendingControlsLock) {
                        while (!pendingControls.isEmpty()
                                && status.acknowledgedSequence >= pendingControls.peekFirst().sequence) {
                            pendingControls.removeFirst();
                        }
                    }
                    markServerPacketReceived();
                }
            } else if (decoded instanceof UdpCodec.MatchAborted aborted) {
                if (isOwnToken(aborted.token)) {
                    sendEventAck(aborted.eventId);
                    if (!sessionEnded) {
                        pendingAbortMessage = aborted.message;
                        reliableEvents.offer(aborted);
                        applyReadyEvents();
                    }
                }
            }
        }
        ReceivedWorld snapshot = latestWorldSnapshot.getAndSet(null);
        if (snapshot != null && !sessionEnded && isOwnToken(snapshot.frame().token)) {
            handleWorldSnapshot(snapshot);
            receivedFirstWorldSnapshot = true;
            markServerPacketReceived();
        }
    }

    private void handleWelcome(UdpCodec.Welcome welcome) {
        if (welcome.clientNonce != clientNonce) {
            return;
        }
        if (assigned && welcome.sessionToken != sessionToken) {
            return;
        }
        if (assigned) {
            // HELLO 重送造成的舊 WELCOME 不得覆蓋較新的事件與快照。
            return;
        }

        sessionToken = welcome.sessionToken;
        redSide = welcome.redSide;
        assigned = true;
        welcome.state.applyTo(renderModel);
        playerRenderCorrection.reset();
        remotePlayerInterpolator.reset();
        observeRemotePlayers(welcome.state.redTeam, welcome.state.blueTeam, welcome.serverTick);
        markServerPacketReceived();
    }

    private void applyReadyEvents() {
        UdpCodec.Decoded next;
        while ((next = reliableEvents.pollNext()) != null) {
            if (next instanceof UdpCodec.Event event) {
                applyOrderedEvent(event);
            } else if (next instanceof UdpCodec.MatchAborted aborted) {
                handleMatchAborted(aborted);
                break;
            }
        }
    }

    private void applyOrderedEvent(UdpCodec.Event event) {
        long eventStarted = TimingDiagnostics.beginDetail();
        double previousBallX = renderModel.ball.x;
        double previousBallY = renderModel.ball.y;
        PlayerVisualPositions playersBefore = captureVisiblePlayers();
        String previousMessage = renderModel.transientMessage;
        int previousMessageTimer = renderModel.transientMessageTimer;
        Boolean previousMessageColor = renderModel.transientMessageIsRed;

        lastCollisionRevision = Math.max(lastCollisionRevision, event.collisionRevision);
        boolean phaseReset = event.type == Packet.EventType.RESET
                || event.type == Packet.EventType.FLOW;
        if (event.type == Packet.EventType.RESET) {
            renderModel.restart();
            lastInputMask = Integer.MIN_VALUE;
        }
        if (phaseReset) {
            event.state.applyTo(renderModel);
        } else {
            event.state.applyToForClient(renderModel);
        }
        if (event.type == Packet.EventType.SERVE) {
            renderModel.getServeHandler().lockNetworkPostServeBackAction();
        }
        if (event.type == Packet.EventType.RED_BLOCK_CONTACT || event.type == Packet.EventType.BLUE_BLOCK_CONTACT) {
            renderModel.blockTouchEffect.show(event.type == Packet.EventType.RED_BLOCK_CONTACT);
        }
        if (event.type != Packet.EventType.SCORE && event.state.rallyOver) {
            // LANDING／RULE 不搶先顯示；FLOW 也不能重啟得分原因的顯示時間。
            renderModel.transientMessage = previousMessage;
            renderModel.transientMessageTimer = Math.min(previousMessageTimer, event.state.transientMessageTimer);
            renderModel.transientMessageIsRed = previousMessageColor;
        }
        if (event.type == Packet.EventType.LANDING && event.state.landingSmoke) {
            renderModel.spikeEffect.spawnSmoke(event.state.ball.x, model.GameConfig.FLOOR_Y);
            renderModel.spikeEffect.stopSpikeTrail();
        }
        if (phaseReset) {
            // 歸位與重新擺球是階段切換，球直接採用 Server 狀態。
            playerRenderCorrection.reset();
            remotePlayerInterpolator.reset();
            observeRemotePlayers(event.state.redTeam, event.state.blueTeam, event.serverTick);
            restoreNewerWorldMotion(event.serverTick);
            return;
        }
        clearSpikeTrailIfLargeCorrection(previousBallX, previousBallY);
        scheduleOwnPlayerCorrections(playersBefore, event.state.redTeam, event.state.blueTeam);
        observeRemotePlayers(event.state.redTeam, event.state.blueTeam, event.serverTick);
        restoreNewerWorldMotion(event.serverTick);
        if (event.type == Packet.EventType.RECEPTION) {
            TimingDiagnostics.end(TimingDiagnostics.Metric.RECEPTION, eventStarted);
        }
    }

    private void handleWorldSnapshot(ReceivedWorld received) {
        UdpCodec.WorldSnapshotFrame frame = received.frame();
        UdpCodec.WorldSnapshotFrame ready = snapshotInbox.offer(frame, lastCollisionRevision);
        if (ready != null) {
            TimingStats stats = TimingDiagnostics.stats();
            if (stats != null) {
                stats.applied(ready.snapshotSequence, ready.serverTick, received.arrivedAtNanos(), System.nanoTime());
            }
            applyWorldSnapshot(ready);
        }
    }

    private void applyWorldSnapshot(UdpCodec.WorldSnapshotFrame frame) {
        long applyStarted = TimingDiagnostics.beginDetail();
        double previousBallX = renderModel.ball.x;
        double previousBallY = renderModel.ball.y;
        PlayerVisualPositions playersBefore = captureVisiblePlayers();

        frame.snapshot.ball.applyTo(renderModel.ball);
        frame.snapshot.redTeam.applyMotionTo(renderModel.redTeam);
        frame.snapshot.blueTeam.applyMotionTo(renderModel.blueTeam);
        frame.snapshot.rallyContacts.applyTo(renderModel);
        renderModel.netFlashFrames = frame.snapshot.netFlashFrames;
        clearSpikeTrailIfLargeCorrection(previousBallX, previousBallY);
        renderModel.syncNetworkVisualEffects(
                frame.snapshot.spikeTrailActive, frame.snapshot.spikeTrailRedSide);
        scheduleOwnPlayerCorrections(playersBefore, frame.snapshot.redTeam, frame.snapshot.blueTeam);
        observeRemotePlayers(frame.snapshot.redTeam, frame.snapshot.blueTeam, frame.serverTick);
        lastAppliedWorldSnapshot = frame;
        TimingDiagnostics.end(TimingDiagnostics.Metric.APPLY_WORK, applyStarted);
    }

    private void restoreNewerWorldMotion(int eventServerTick) {
        if (lastAppliedWorldSnapshot != null && lastAppliedWorldSnapshot.serverTick > eventServerTick) {
            applyWorldSnapshot(lastAppliedWorldSnapshot);
        }
    }

    private void clearSpikeTrailIfLargeCorrection(double previousBallX, double previousBallY) {
        if (Math.hypot(renderModel.ball.x - previousBallX,
                renderModel.ball.y - previousBallY) > SPIKE_TRAIL_CLEAR_DISTANCE) {
            renderModel.spikeEffect.clearSpikeTrail();
        }
    }

    private PlayerVisualPositions captureVisiblePlayers() {
        Player[] red = renderModel.redTeam.getPlayers();
        Player[] blue = renderModel.blueTeam.getPlayers();
        Player[] players = new Player[red.length + blue.length];
        System.arraycopy(red, 0, players, 0, red.length);
        System.arraycopy(blue, 0, players, red.length, blue.length);
        double[] x = new double[players.length];
        double[] y = new double[players.length];
        for (int i = 0; i < players.length; i++) {
            x[i] = playerRenderCorrection.renderedX(players[i]);
            y[i] = playerRenderCorrection.renderedY(players[i]);
        }
        return new PlayerVisualPositions(players, x, y);
    }

    private void scheduleOwnPlayerCorrections(PlayerVisualPositions before,
                                              Packet.TeamState redState, Packet.TeamState blueState) {
        Packet.TeamState ownState = redSide ? redState : blueState;
        for (int i = 0; i < ownState.players.size(); i++) {
            int index = redSide ? i : redState.players.size() + i;
            playerRenderCorrection.schedule(
                    before.players[index], before.x[index], before.y[index]
            );
        }
    }

    private void observeRemotePlayers(Packet.TeamState redState, Packet.TeamState blueState, int tick) {
        Packet.TeamState state = redSide ? blueState : redState;
        Team team = redSide ? renderModel.blueTeam : renderModel.redTeam;
        Player[] players = team.getPlayers();
        for (int i = 0; i < players.length && i < state.players.size(); i++) {
            players[i].assetName = state.players.get(i).assetName;
            remotePlayerInterpolator.observe(players[i], state.players.get(i), tick);
        }
    }

    private static final class PlayerVisualPositions {
        final Player[] players;
        final double[] x;
        final double[] y;

        PlayerVisualPositions(Player[] players, double[] x, double[] y) {
            this.players = players;
            this.x = x;
            this.y = y;
        }
    }

    private void handleMatchAborted(UdpCodec.MatchAborted aborted) {
        sessionEnded = true;
        endMessage = aborted.message;
        pendingAbortMessage = null;
        terminationAckUntilNanos = nanoTime.getAsLong() + TERMINATION_ACK_GRACE_NANOS;
        controlRetryExecutor.shutdownNow();
    }

    private void processControls(boolean restartDown, boolean cancelResetDown) {
        boolean restartPressed = restartDown && !previousRestartDown;
        boolean cancelPressed = cancelResetDown && !previousCancelDown;
        previousRestartDown = restartDown;
        previousCancelDown = cancelResetDown;

        if (restartPressed) {
            queueControl(UdpCodec.ControlAction.RESET_REQUEST);
        } else if (cancelPressed) {
            queueControl(UdpCodec.ControlAction.CANCEL_RESET);
        }
    }

    private void queueControl(UdpCodec.ControlAction action) {
        PendingControl pending = new PendingControl(++controlSequence, action, nanoTime.getAsLong());
        synchronized (pendingControlsLock) {
            pendingControls.addLast(pending);
        }
        sendPendingControl(pending);
    }

    private void retryPendingControls() {
        if (sessionEnded || !assigned) {
            return;
        }
        PendingControl[] pending;
        synchronized (pendingControlsLock) {
            pending = pendingControls.toArray(new PendingControl[0]);
        }
        long now = nanoTime.getAsLong();
        for (PendingControl control : pending) {
            if (now - control.firstSentNanos >= CONTROL_ACK_TIMEOUT_NANOS) {
                TimingDiagnostics.record("control timeout");
                endLocally("重設控制確認逾時，連線已中止。");
                return;
            }
            if (now - control.lastSentNanos >= CONTROL_RESEND_INTERVAL_NANOS) {
                TimingDiagnostics.count(TimingDiagnostics.Counter.CONTROL_RETRY);
                sendPendingControl(control);
            }
        }
    }

    private void sendPendingControl(PendingControl pending) {
        if (!assigned || transport.isClosed()) {
            return;
        }
        try {
            byte[] data = UdpCodec.control(sessionToken, pending.sequence, pending.action);
            transport.send(data);
            pending.lastSentNanos = nanoTime.getAsLong();
        } catch (IOException exception) {
            endLocally();
        }
    }

    private void sendInputIfNeeded(ControlInput input) {
        int mask = Packet.encodeInput(input);
        long now = nanoTime.getAsLong();
        boolean changed = mask != lastInputMask;
        boolean heartbeat = now - lastInputSendNanos >= INPUT_HEARTBEAT_NANOS;
        if (!changed && !heartbeat) {
            return;
        }

        try {
            byte[] data = UdpCodec.input(sessionToken, ++inputSequence, mask);
            transport.send(data);
            lastInputMask = mask;
            lastInputSendNanos = now;
        } catch (IOException exception) {
            endLocally();
        }
    }

    private void sendEventAck(int eventId) {
        if (!assigned || transport.isClosed()) {
            return;
        }
        try {
            byte[] data = UdpCodec.eventAck(sessionToken, eventId);
            transport.send(data);
        } catch (IOException exception) {
            endLocally();
        }
    }

    private void resendHelloIfNeeded() {
        if (nanoTime.getAsLong() - lastHelloNanos >= HELLO_INTERVAL_NANOS) {
            TimingDiagnostics.count(TimingDiagnostics.Counter.HELLO_RETRY);
            sendHello();
        }
    }

    private void sendHello() {
        try {
            byte[] data = UdpCodec.hello(clientNonce);
            transport.send(data);
            lastHelloNanos = nanoTime.getAsLong();
        } catch (IOException exception) {
            endLocally();
        }
    }

    private ControlInput toWorldInput(ControlInput keyboardInput) {
        return redSide ? keyboardInput.copy() : keyboardInput.mirroredHorizontally();
    }

    private boolean isOwnToken(long token) {
        return assigned && token == sessionToken;
    }

    private void markServerPacketReceived() {
        lastServerPacketNanos = nanoTime.getAsLong();
    }

    private void closeAfterTerminationAckGrace() {
        if (terminationAckUntilNanos > 0 && nanoTime.getAsLong() >= terminationAckUntilNanos) {
            transport.close();
            terminationAckUntilNanos = 0;
        }
    }

    private void endLocally() {
        endLocally(GameServer.MATCH_ABORTED_MESSAGE);
    }

    private synchronized void endLocally(String message) {
        if (!sessionEnded) {
            sessionEnded = true;
            endMessage = message;
        }
        controlRetryExecutor.shutdownNow();
        transport.close();
    }

    @Override
    public boolean isBluePerspective() {
        return assigned && !redSide;
    }

    @Override
    public String getConnectionMessage() {
        if (sessionEnded) {
            return endMessage;
        }
        if (!assigned) {
            return "正在連線到 " + hostIp + ":5001";
        }
        if (!receivedFirstWorldSnapshot) {
            return redSide ? "已加入為 Player 1，等待 Player 2" : "已加入為 Player 2，等待 Player 1";
        }
        return "已連線";
    }

    @Override
    public String getResetMessage() {
        if (redResetConfirmed && !blueResetConfirmed) {
            return "紅隊已確認重設，等待藍隊，按 N 取消";
        }
        if (blueResetConfirmed && !redResetConfirmed) {
            return "藍隊已確認重設，等待紅隊，按 N 取消";
        }
        return null;
    }

    @Override
    public boolean isConnected() {
        return assigned && receivedFirstWorldSnapshot && !sessionEnded;
    }

    @Override
    public boolean isSessionEnded() {
        return sessionEnded;
    }

    @Override
    public double getRenderedPlayerX(Player player) {
        return assigned && player.redSide != redSide
                ? remotePlayerInterpolator.renderedX(player)
                : playerRenderCorrection.renderedX(player);
    }

    @Override
    public double getRenderedPlayerY(Player player) {
        return assigned && player.redSide != redSide
                ? remotePlayerInterpolator.renderedY(player)
                : playerRenderCorrection.renderedY(player);
    }

    @Override
    public String getRenderedPlayerAsset(Player player) {
        // MB 的圖片不得比 Server 的 BLOCK／ATTACK_READY 判定框落後兩 tick。
        return assigned && player.redSide != redSide && !(player instanceof QuickAttacker)
                ? remotePlayerInterpolator.renderedAsset(player)
                : player.assetName;
    }

    @Override
    public boolean getRenderedPlayerMirror(Player player) {
        return assigned && player.redSide != redSide && !(player instanceof QuickAttacker)
                ? remotePlayerInterpolator.renderedMirror(player)
                : player.mirrorImage;
    }

    @Override
    public void close() {
        if (!sessionEnded && assigned) {
            sendDisconnectControl();
        }
        endLocally();
    }

    private void sendDisconnectControl() {
        PendingControl disconnect = new PendingControl(++controlSequence, UdpCodec.ControlAction.DISCONNECT, nanoTime.getAsLong());
        for (int i = 0; i < 3; i++) {
            try {
                byte[] data = UdpCodec.control(sessionToken, disconnect.sequence, disconnect.action);
                transport.send(data);
            } catch (IOException ignored) {
                return;
            }
        }
    }

    private static final class PendingControl {
        final int sequence;
        final UdpCodec.ControlAction action;
        final long firstSentNanos;
        volatile long lastSentNanos;

        PendingControl(int sequence, UdpCodec.ControlAction action, long firstSentNanos) {
            this.firstSentNanos = firstSentNanos;
            this.sequence = sequence;
            this.action = action;
        }
    }
}
