package model.ball;

import java.util.ArrayList;
import java.util.List;

/**
 * 手部由等寬曲線及圓形兩端構成。中心線以手框中心為原點，預先旋轉並以紅方為基準。
 * 繪圖、AI 和正式判定共用同一組線段。球心掃過的判定半徑為手部半寬加球半徑。
 */
public final class BlockSurface {
    private static final int SEGMENTS = 32;
    private static final double CLEARANCE = 1e-5;

    public record Point(double x, double y) {}
    /** x、y 是分離後球心相對本幀手框中心的世界座標差。 */
    public record Contact(double x, double y, double nx, double ny, double tipWeight) {}

    private final List<Point> spine;
    private final double width;
    private final double height;
    private final double rotationDegrees;
    private final double reach;

    public BlockSurface(double width, double height, double rotationDegrees,
            double curvature, double tipBend, double tipRatio) {
        if (!(width > 0 && height > width) || !Double.isFinite(height)
                || !Double.isFinite(rotationDegrees) || !Double.isFinite(curvature)
                || !Double.isFinite(tipBend) || !(tipRatio > 0 && tipRatio <= 1)) {
            throw new IllegalArgumentException("Invalid hand surface");
        }
        this.width = width;
        this.height = height;
        this.rotationDegrees = rotationDegrees;
        double angle = Math.toRadians(rotationDegrees);
        double cos = Math.cos(angle), sin = Math.sin(angle);
        var points = new ArrayList<Point>(SEGMENTS + 1);
        double maxDistance = 0;
        for (int i = 0; i <= SEGMENTS; i++) {
            double t = (double) i / SEGMENTS;
            // 弦線兩端保留半個手寬作圓頭。指尖額外彎曲在接回手掌時斜率為零。
            double tip = Math.max(0, 1 - t / tipRatio);
            double x = (4 * t * (1 - t)) * curvature - tipBend * tip * tip;
            double y = (height - width) * (t - .5);
            points.add(new Point(x * cos - y * sin, x * sin + y * cos));
            maxDistance = Math.max(maxDistance, Math.hypot(x, y));
        }
        spine = List.copyOf(points);
        reach = maxDistance + width / 2;
    }

    public List<Point> spine() { return spine; }
    public double width() { return width; }
    public double height() { return height; }
    public double rotationDegrees() { return rotationDegrees; }

    /** 傳入幀末球心相對手框中心的位置，以及此幀相對位移。剛伸手或只查當下重疊時位移為零。 */
    public Contact contact(double x, double y, double stepX, double stepY, double radius, double direction) {
        if (Math.abs(x) > reach + radius + Math.abs(stepX)
                || Math.abs(y) > reach + radius + Math.abs(stepY)) return null;
        double sx = (x - stepX) * direction, sy = y - stepY;
        double vx = stepX * direction, vy = stepY;
        double r = width / 2 + radius;
        double time = firstContact(sx, sy, vx, vy, r);
        if (time > 1) return null;
        double bx = sx + time * vx, by = sy + time * vy;
        double nearest = Double.POSITIVE_INFINITY;
        boolean onTip = false;
        double nx = 0, ny = 0;
        for (int i = 0; i < SEGMENTS; i++) {
            Point a = spine.get(i), b = spine.get(i + 1);
            double dx = b.x - a.x, dy = b.y - a.y;
            double u = Math.clamp(((bx - a.x) * dx + (by - a.y) * dy) / (dx * dx + dy * dy), 0, 1);
            double qx = a.x + u * dx, qy = a.y + u * dy;
            double distance = Math.hypot(bx - qx, by - qy);
            if (distance >= nearest) continue;
            nearest = distance;
            onTip = i == 0 && u == 0;
            if (distance > CLEARANCE) {
                nx = (bx - qx) / distance;
                ny = (by - qy) / distance;
            } else {
                // 首次伸手時球心可能正好在中心線上，取迎球面的垂線。
                double length = Math.hypot(dx, dy);
                nx = dy / length;
                ny = -dx / length;
            }
        }
        double weight = 0;
        if (onTip) {
            Point tip = spine.getFirst(), next = spine.get(1);
            double tx = tip.x - next.x, ty = tip.y - next.y;
            weight = Math.max(0, (nx * tx + ny * ty) / Math.hypot(tx, ty));
        }
        double push = CLEARANCE;
        if (nearest < r - CLEARANCE) {
            // 突然伸手時球已在曲面內。從框外沿法線反查最外緣，避免推離一段卻卡在另一段。
            double distance = 2 * (reach + radius) + CLEARANCE;
            double entry = firstContact(bx + nx * distance, by + ny * distance,
                    -nx * distance, -ny * distance, r);
            push += (1 - entry) * distance;
        }
        return new Contact((bx + nx * push) * direction, by + ny * push,
                nx * direction, ny, weight);
    }

    /** 對每一段取最早進入圓端或直邊的時間，避免高速球從指尖兩側直接越過。 */
    private double firstContact(double x, double y, double vx, double vy, double r) {
        double speedSquared = vx * vx + vy * vy;
        double first = Double.POSITIVE_INFINITY;
        for (int i = 0; i <= SEGMENTS; i++) {
            Point a = spine.get(i);
            double rx = x - a.x, ry = y - a.y;
            double c = rx * rx + ry * ry - r * r;
            if (c <= 0) return 0;
            double dot = rx * vx + ry * vy;
            double disc = dot * dot - speedSquared * c;
            if (dot < 0 && disc >= 0) first = Math.min(first, c / (-dot + Math.sqrt(disc)));
            if (i == SEGMENTS) break;

            Point b = spine.get(i + 1);
            double dx = b.x - a.x, dy = b.y - a.y;
            double lengthSquared = dx * dx + dy * dy;
            double along = rx * dx + ry * dy;
            double cross = rx * dy - ry * dx;
            double edge = r * Math.sqrt(lengthSquared);
            if (Math.abs(cross) <= edge) {
                if (along >= 0 && along <= lengthSquared) return 0;
                continue;
            }
            double change = vx * dy - vy * dx;
            if (cross * change >= 0) continue;
            double time = (Math.copySign(edge, cross) - cross) / change;
            if (time >= first || time > 1) continue;
            double projection = along + time * (vx * dx + vy * dy);
            if (projection >= 0 && projection <= lengthSquared) first = time;
        }
        return first;
    }
}
