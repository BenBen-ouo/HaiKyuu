/*
Swing 遊戲畫面面板，負責固定 60 tick/s 更新與重繪。
連線模式每個 tick 交由 GameClient 執行本地預測與 UDP 封包處理，並顯示網路狀態。
*/
package view;

import controller.GameController;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Color;
import java.awt.GridLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.BorderFactory;
import javax.swing.SwingConstants;
import javax.swing.JPanel;
import model.GameConfig;
import model.GameModel;
import model.FixedTickSchedule;
import network.NetworkView;
import network.TimingDiagnostics;

public final class GamePanel extends JPanel {
    @java.io.Serial
    private static final long serialVersionUID = 1L;
    private static final int PAUSE_BUTTON_X_PX = 12;
    private static final int PAUSE_BUTTON_Y_PX = 12;
    private static final int PAUSE_BUTTON_WIDTH_PX = 72;
    private static final int PAUSE_BUTTON_HEIGHT_PX = 40;
    private static final int PAUSE_PANEL_WIDTH_PX = 280;
    private static final int PAUSE_PANEL_HEIGHT_PX = 120;

    /** 視窗持有執行緒與連線，不能序列化成可恢復的對局。 */
    @java.io.Serial
    private void writeObject(java.io.ObjectOutputStream output) throws java.io.IOException {
        throw new java.io.NotSerializableException(GamePanel.class.getName());
    }
    private final transient GameModel model;
    private final transient GameController controller;
    private final transient NetworkView networkView;
    private final transient GameRenderer renderer = new GameRenderer();
    private final transient NetworkStatusRenderer networkStatusRenderer = new NetworkStatusRenderer();
    private transient Thread gameLoop;
    // 快照和發布時間一起交給 EDT，避免新舊幀交錯而誤算等待時間。
    private record PublishedFrame(RenderFrame frame, long publishedAt) {}
    private transient volatile PublishedFrame published;
    private transient long lastPaintStarted;
    private transient PublishedFrame lastPainted;

    @java.io.Serial
    private void readObject(java.io.ObjectInputStream input) throws java.io.IOException {
        throw new java.io.InvalidObjectException("GamePanel must be constructed for a new match");
    }

    public GamePanel(GameModel model, GameController controller) {
        this(model, controller, null);
    }

    public GamePanel(GameModel model, GameController controller, NetworkView networkView) {
        this.model = model;
        this.controller = controller;
        this.networkView = networkView;
        publishFrame();
        setPreferredSize(new Dimension(GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT));
        setFocusable(true);
        setLayout(null);
        if (networkView == null && controller.canPause()) addPauseControls();
        renderer.prepareForFirstFrame();
    }

    private void addPauseControls() {
        JButton pause = new JButton("Pause");
        pause.setFocusable(false);
        pause.setBounds(PAUSE_BUTTON_X_PX, PAUSE_BUTTON_Y_PX, PAUSE_BUTTON_WIDTH_PX, PAUSE_BUTTON_HEIGHT_PX);
        JPanel overlay = new JPanel(new GridLayout(2, 1, 0, 12));
        overlay.setBackground(new Color(241, 246, 250));
        overlay.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Color.GRAY),
                BorderFactory.createEmptyBorder(16, 24, 16, 24)));
        overlay.setBounds((GameConfig.SCREEN_WIDTH - PAUSE_PANEL_WIDTH_PX) / 2,
                (GameConfig.SCREEN_HEIGHT - PAUSE_PANEL_HEIGHT_PX) / 2, PAUSE_PANEL_WIDTH_PX, PAUSE_PANEL_HEIGHT_PX);
        overlay.add(new JLabel("遊戲已暫停", SwingConstants.CENTER));
        JButton resume = new JButton("繼續遊戲");
        resume.setFocusable(false);
        overlay.add(resume);
        overlay.setVisible(false);
        pause.addActionListener(event -> {
            controller.setPaused(true);
            pause.setEnabled(false);
            overlay.setVisible(true);
            repaint();
        });
        resume.addActionListener(event -> {
            controller.setPaused(false);
            overlay.setVisible(false);
            pause.setEnabled(true);
            requestFocusInWindow();
            repaint();
        });
        add(overlay);
        add(pause);
    }

    public synchronized void startGameLoop() {
        if (gameLoop != null && gameLoop.isAlive()) return;
        gameLoop = new Thread(this::runGameLoop, "haikyuu-game-loop");
        gameLoop.setDaemon(true);
        gameLoop.start();
    }

    private void publishFrame() {
        published = new PublishedFrame(RenderFrame.capture(model, networkView), TimingDiagnostics.begin());
    }

    private void runGameLoop() {
        FixedTickSchedule schedule = new FixedTickSchedule(System.nanoTime(), GameConfig.TICKS_PER_SECOND);

        try {
            while (!Thread.currentThread().isInterrupted()) {
                long lateNanos = System.nanoTime() - schedule.nextDeadlineNanos();
                TimingDiagnostics.sample(TimingDiagnostics.Metric.UPDATE_LATE, Math.max(0, lateNanos));
                // 暫停時保留最後一份快照。按鈕、視窗露出等 Swing 事件仍可要求重繪。
                if (networkView != null || !controller.isPaused()) {
                    long updateStarted = TimingDiagnostics.begin();
                    long controllerStarted = TimingDiagnostics.beginDetail();
                    controller.update();
                    TimingDiagnostics.end(TimingDiagnostics.Metric.CONTROLLER, controllerStarted);
                    long captureStarted = TimingDiagnostics.beginDetail();
                    publishFrame();
                    TimingDiagnostics.end(TimingDiagnostics.Metric.CAPTURE, captureStarted);
                    TimingDiagnostics.end(TimingDiagnostics.Metric.UPDATE, updateStarted);
                    repaint();
                }

                if (schedule.completeTick(System.nanoTime())) {
                    TimingDiagnostics.count(TimingDiagnostics.Counter.UPDATE_CATCH_UP);
                }
                sleepUntil(schedule.nextDeadlineNanos());
            }
        } catch (RuntimeException exception) {
            TimingDiagnostics.record("game update failed: " + exception.getClass().getSimpleName());
            exception.printStackTrace();
            if (networkView != null) networkView.close();
            javax.swing.SwingUtilities.invokeLater(() -> javax.swing.JOptionPane.showMessageDialog(
                    this, "遊戲更新失敗，請重新開啟對局。", "遊戲中止", javax.swing.JOptionPane.ERROR_MESSAGE));
        }
    }

    public synchronized void stopGameLoop() {
        if (gameLoop != null) {
            gameLoop.interrupt();
        }
    }

    private void sleepUntil(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            return;
        }
        try {
            Thread.sleep(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        long paintStarted = TimingDiagnostics.begin();
        long backgroundStarted = TimingDiagnostics.beginDetail();
        super.paintComponent(graphics);
        TimingDiagnostics.end(TimingDiagnostics.Metric.BACKGROUND, backgroundStarted);
        PublishedFrame selected = published;
        if (paintStarted != 0) {
            if (lastPaintStarted != 0) {
                TimingDiagnostics.sample(TimingDiagnostics.Metric.PAINT_GAP, paintStarted - lastPaintStarted);
            }
            if (selected != lastPainted && selected.publishedAt() != 0) {
                TimingDiagnostics.sample(TimingDiagnostics.Metric.FRAME_WAIT, System.nanoTime() - selected.publishedAt());
                lastPainted = selected;
            }
            lastPaintStarted = paintStarted;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            RenderFrame frame = selected.frame();
            renderer.render(g, frame);
            long overlayStarted = TimingDiagnostics.beginDetail();
            networkStatusRenderer.draw(g, frame.connection());
            TimingDiagnostics.end(TimingDiagnostics.Metric.OVERLAY, overlayStarted);
        } finally {
            g.dispose();
        }
        TimingDiagnostics.end(TimingDiagnostics.Metric.PAINT, paintStarted);
    }
}
