/*
繪製 UDP 連線狀態與雙方重設確認提示。
這些文字永遠使用未鏡像座標，確保所有 Client 都可正常閱讀。
*/
package view;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import model.GameConfig;

public class NetworkStatusRenderer {
    private static final Font CONNECTION_FONT = new Font("Microsoft JhengHei", Font.BOLD, 20);
    private static final Font RESET_FONT = new Font("Microsoft JhengHei", Font.BOLD, 24);
    private static final Color CONNECTED_BORDER = new Color(30, 130, 70);
    private static final Color WAITING_BORDER = new Color(200, 80, 30);
    private static final Color CONNECTED_FILL = new Color(225, 250, 232);
    private static final Color WAITING_FILL = new Color(255, 236, 220);
    private static final AlphaComposite CONNECTION_COMPOSITE = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.9f);

    public void draw(Graphics2D g, RenderFrame.Connection networkView) {
        if (networkView == null) {
            return;
        }
        drawConnectionMessage(g, networkView);
        drawResetMessage(g, networkView);
    }

    private void drawConnectionMessage(Graphics2D g, RenderFrame.Connection networkView) {
        String text = networkView.message();
        g.setFont(CONNECTION_FONT);
        FontMetrics metrics = g.getFontMetrics();
        int width = metrics.stringWidth(text) + 28;
        int height = metrics.getHeight() + 18;
        int x = GameConfig.SCREEN_WIDTH / 2 - width / 2;
        int y = 55;

        Color border = networkView.connected() ? CONNECTED_BORDER : WAITING_BORDER;
        Color fill = networkView.connected() ? CONNECTED_FILL : WAITING_FILL;
        g.setComposite(CONNECTION_COMPOSITE);
        g.setColor(fill);
        g.fillRoundRect(x, y, width, height, 16, 16);
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(border);
        g.drawRoundRect(x, y, width, height, 16, 16);
        g.setColor(Color.BLACK);
        g.drawString(text, x + 14, y + 9 + metrics.getAscent());
    }

    private void drawResetMessage(Graphics2D g, RenderFrame.Connection networkView) {
        String text = networkView.resetMessage();
        if (text == null) {
            return;
        }

        g.setFont(RESET_FONT);
        FontMetrics metrics = g.getFontMetrics();
        int width = metrics.stringWidth(text) + 36;
        int height = metrics.getHeight() + 20;
        int x = GameConfig.SCREEN_WIDTH / 2 - width / 2;
        int y = GameConfig.SCREEN_HEIGHT / 2 - height / 2;

        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.92f));
        g.setColor(new Color(255, 250, 205));
        g.fillRoundRect(x, y, width, height, 20, 20);
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(new Color(170, 125, 0));
        g.drawRoundRect(x, y, width, height, 20, 20);
        g.setColor(Color.BLACK);
        g.drawString(text, x + 18, y + 10 + metrics.getAscent());
    }
}
