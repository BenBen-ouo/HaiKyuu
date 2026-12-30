/*
繪製扣球軌跡與落地煙霧。
煙霧圖層與模糊器會重複使用，避免每幀配置全螢幕影像；輸出效果維持原本的 5×5 高斯近似模糊。
*/
package view;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.MultipleGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.util.List;
import model.GameConfig;

public class SpikeEffectRenderer {
    private static final float RED_HUE = 0.0f;
    private static final float BLUE_HUE = 0.61f;
    private static final float TRAIL_SATURATION = 0.9f;
    private static final float TRAIL_BRIGHTNESS = 1.0f;
    private static final float TRAIL_OUTER_WIDTH_PX = 12.0f;
    private static final float TRAIL_INNER_WIDTH_PX = 5.0f;
    private static final int TRAIL_OUTER_ALPHA = 100;
    private static final int TRAIL_INNER_ALPHA = 225;
    private static final Color RED_TRAIL = Color.getHSBColor(RED_HUE, TRAIL_SATURATION, TRAIL_BRIGHTNESS);
    private static final Color BLUE_TRAIL = Color.getHSBColor(BLUE_HUE, TRAIL_SATURATION, TRAIL_BRIGHTNESS);
    private static final AlphaComposite SMOKE_COMPOSITE = AlphaComposite.SrcOver.derive(.6f);
    private static final double SMOKE_PARTICLE_ALPHA = 0.20;
    private static final float SMOKE_CENTER_SHADE = 0.18f;
    private static final float SMOKE_EDGE_SHADE = 0.12f;
    private static final float SMOKE_EDGE_ALPHA_MULTIPLIER = 0.5f;
    private static final float SMOKE_VERTICAL_SCALE = 0.6f;
    private static final int BLUR_KERNEL_SIZE = 5;
    // 模糊向外擴張一個半徑，另留一個半徑隔開 EDGE_NO_OP，以及一像素反鋸齒。
    private static final int SMOKE_PADDING = 2 * (BLUR_KERNEL_SIZE / 2) + 1;
    private static final int[] GAUSSIAN_WEIGHTS = {1, 4, 6, 4, 1};
    private static final float GAUSSIAN_WEIGHT_SUM = 256f;
    private static final float[] GRADIENT_DISTANCES = {0.0f, 0.6f, 1.0f};
    private final ConvolveOp smokeBlur = new ConvolveOp(
            new Kernel(BLUR_KERNEL_SIZE, BLUR_KERNEL_SIZE, createGaussianKernel()),
            ConvolveOp.EDGE_NO_OP,
            null
    );

    private final TrailStyle[] redStyles = new TrailStyle[TRAIL_INNER_ALPHA + 1];
    private final TrailStyle[] blueStyles = new TrailStyle[TRAIL_INNER_ALPHA + 1];
    private BufferedImage smokeLayer;
    private BufferedImage blurredSmoke;

    /** 只在離屏畫布預熱漸層、模糊器及圖層配置，不讀取或產生模型煙霧。 */
    void prepareRenderResources(Graphics2D g) {
        var blob = new RenderFrame.SmokeBlob(0, 0, 1, 1, 0, List.of(1f, 1f, 1f, 1f, 1f, 1f));
        drawSmoke(g, List.of(new RenderFrame.Smoke(GameConfig.SCREEN_WIDTH / 2.0, GameConfig.FLOOR_Y,
                25, 50, 50, List.of(blob))));
    }

    public void draw(Graphics2D g, RenderFrame frame) {
        drawTrail(g, frame.trail());
        drawSmoke(g, frame.smoke());
    }

    private void drawTrail(Graphics2D g, List<RenderFrame.TrailPoint> points) {
        if (points.size() < 2) {
            return;
        }

        Graphics2D trailGraphics = (Graphics2D) g.create();
        try {
            trailGraphics.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
            );

            for (int i = 0; i < points.size() - 1; i++) {
                RenderFrame.TrailPoint first = points.get(i);
                RenderFrame.TrailPoint second = points.get(i + 1);

                // 不把紅、藍兩隊不同扣球的軌跡接成一條線。
                if (first.isRedTeam() != second.isRedTeam()) {
                    continue;
                }

                double lifeRatio = averageLifeRatio(first, second);
                if (lifeRatio <= 0) {
                    continue;
                }

                TrailStyle style = trailStyle(first.isRedTeam(), lifeRatio);
                drawTrailSegment(trailGraphics, first, second, style.outerColor(), style.outerStroke());
                drawTrailSegment(trailGraphics, first, second, style.innerColor(), style.innerStroke());
            }
        } finally {
            trailGraphics.dispose();
        }
    }

    private double averageLifeRatio(RenderFrame.TrailPoint first, RenderFrame.TrailPoint second) {
        return (
                (double) first.remainingFrames() / first.maxFrames()
                        + (double) second.remainingFrames() / second.maxFrames()
        ) / 2.0;
    }

    private record TrailStyle(double ratio, Color outerColor, BasicStroke outerStroke,
            Color innerColor, BasicStroke innerStroke) {}

    private TrailStyle trailStyle(boolean red, double ratio) {
        TrailStyle[] styles = red ? redStyles : blueStyles;
        int alpha = (int) (TRAIL_INNER_ALPHA * ratio);
        TrailStyle style = styles[alpha];
        // 透明度只用於限制快取大小，同索引仍需比對精確比例，避免改變線寬。
        if (style == null || style.ratio() != ratio) {
            Color base = red ? RED_TRAIL : BLUE_TRAIL;
            style = new TrailStyle(ratio,
                    new Color(base.getRed(), base.getGreen(), base.getBlue(), (int) (TRAIL_OUTER_ALPHA * ratio)),
                    new BasicStroke((float) (TRAIL_OUTER_WIDTH_PX * ratio), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND),
                    new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha),
                    new BasicStroke((float) (TRAIL_INNER_WIDTH_PX * ratio), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            styles[alpha] = style;
        }
        return style;
    }

    private void drawTrailSegment(Graphics2D g, RenderFrame.TrailPoint first, RenderFrame.TrailPoint second,
            Color color, BasicStroke stroke) {
        g.setColor(color);
        g.setStroke(stroke);
        g.drawLine((int) first.x(), (int) first.y(), (int) second.x(), (int) second.y());
    }

    private void drawSmoke(Graphics2D g, List<RenderFrame.Smoke> smokeParticles) {
        if (smokeParticles.isEmpty()) {
            return;
        }

        Rectangle region = smokeBounds(smokeParticles);
        if (region.isEmpty()) return;
        ensureSmokeBuffers();

        Graphics2D smokeGraphics = smokeLayer.createGraphics();
        try {
            // 維持原畫布座標與漸層取樣，舊區域不參與本幀濾鏡或合成。
            smokeGraphics.setComposite(AlphaComposite.Clear);
            smokeGraphics.fillRect(region.x, region.y, region.width, region.height);
            smokeGraphics.setComposite(AlphaComposite.SrcOver);
            smokeGraphics.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
            );
            for (RenderFrame.Smoke particle : smokeParticles) {
                drawSmokeParticle(smokeGraphics, particle);
            }
        } finally {
            smokeGraphics.dispose();
        }

        BufferedImage source = smokeLayer.getSubimage(region.x, region.y, region.width, region.height);
        BufferedImage result = blurredSmoke.getSubimage(region.x, region.y, region.width, region.height);
        smokeBlur.filter(source, result);

        Graphics2D outputGraphics = (Graphics2D) g.create();
        try {
            outputGraphics.setComposite(SMOKE_COMPOSITE);
            outputGraphics.drawImage(result, region.x, region.y, null);
        } finally {
            outputGraphics.dispose();
        }
    }

    private void drawSmokeParticle(Graphics2D g, RenderFrame.Smoke particle) {
        double lifeRatio = (double) particle.remainingFrames() / particle.maxFrames();
        if (lifeRatio <= 0) {
            return;
        }

        float baseAlpha = (float) (SMOKE_PARTICLE_ALPHA * lifeRatio);
        float radius = (float) particle.currentRadius();
        float centerX = (float) particle.x();
        float centerY = (float) particle.y();

        for (RenderFrame.SmokeBlob blob : particle.blobs()) {
            float blobRadius = radius * blob.radiusMultiplier();
            float blobX = centerX + blob.offsetX();
            float blobY = centerY + blob.offsetY();
            g.setPaint(createSmokeGradient(blobX, blobY, blobRadius, baseAlpha, blob.alphaMultiplier()));
            g.fill(createSmokeShape(blob, blobX, blobY, blobRadius));
        }
    }

    private RadialGradientPaint createSmokeGradient(
            float blobX,
            float blobY,
            float blobRadius,
            float baseAlpha,
            float alphaMultiplier
    ) {
        Color[] colors = {
                new Color(SMOKE_CENTER_SHADE, SMOKE_CENTER_SHADE, SMOKE_CENTER_SHADE, baseAlpha * alphaMultiplier),
                new Color(SMOKE_EDGE_SHADE, SMOKE_EDGE_SHADE, SMOKE_EDGE_SHADE, baseAlpha * alphaMultiplier * SMOKE_EDGE_ALPHA_MULTIPLIER),
                new Color(0f, 0f, 0f, 0f)
        };
        return new RadialGradientPaint(
                new Point2D.Float(blobX, blobY),
                blobRadius,
                GRADIENT_DISTANCES,
                colors,
                MultipleGradientPaint.CycleMethod.NO_CYCLE
        );
    }

    private Shape createSmokeShape(
            RenderFrame.SmokeBlob blob,
            float blobX,
            float blobY,
            float blobRadius
    ) {
        List<Float> offsets = blob.shape();
        Path2D.Float shape = new Path2D.Float();

        for (int pointIndex = 0; pointIndex < offsets.size(); pointIndex++) {
            double angle = 2.0 * Math.PI * pointIndex / offsets.size();
            float multiplier = offsets.get(pointIndex);
            float x = blobX + (float) Math.cos(angle) * blobRadius * multiplier;
            float y = blobY + (float) Math.sin(angle) * blobRadius * multiplier * SMOKE_VERTICAL_SCALE;

            if (pointIndex == 0) {
                shape.moveTo(x, y);
            } else {
                shape.lineTo(x, y);
            }
        }

        shape.closePath();
        AffineTransform rotation = AffineTransform.getRotateInstance(
                blob.rotationRadians(),
                blobX,
                blobY
        );
        return rotation.createTransformedShape(shape);
    }

    private void ensureSmokeBuffers() {
        int width = GameConfig.SCREEN_WIDTH;
        int height = GameConfig.SCREEN_HEIGHT;
        if (smokeLayer != null && smokeLayer.getWidth() == width && smokeLayer.getHeight() == height) {
            return;
        }

        smokeLayer = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        blurredSmoke = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    }

    private Rectangle smokeBounds(List<RenderFrame.Smoke> particles) {
        Rectangle bounds = new Rectangle();
        for (var particle : particles) {
            for (var blob : particle.blobs()) {
                // 以最長頂點半徑包住任何旋轉角度，垂直壓縮只會縮小此範圍。
                float maxOffset = 0;
                for (float offset : blob.shape()) maxOffset = Math.max(maxOffset, offset);
                int radius = (int) Math.ceil((float) particle.currentRadius() * blob.radiusMultiplier() * maxOffset);
                int x = (int) Math.floor((float) particle.x() + blob.offsetX());
                int y = (int) Math.floor((float) particle.y() + blob.offsetY());
                var box = new Rectangle(x - radius, y - radius, 2 * radius + 1, 2 * radius + 1);
                if (bounds.isEmpty()) bounds.setBounds(box);
                else bounds.add(box);
            }
        }
        // 完全在畫布外的圖形不會進入原本的全畫面模糊。
        Rectangle screen = new Rectangle(GameConfig.SCREEN_WIDTH, GameConfig.SCREEN_HEIGHT);
        if (!bounds.intersects(screen)) return new Rectangle();
        bounds.grow(SMOKE_PADDING, SMOKE_PADDING);
        return bounds.intersection(screen);
    }

    private static float[] createGaussianKernel() {
        float[] kernelValues = new float[BLUR_KERNEL_SIZE * BLUR_KERNEL_SIZE];

        for (int row = 0; row < BLUR_KERNEL_SIZE; row++) {
            for (int column = 0; column < BLUR_KERNEL_SIZE; column++) {
                kernelValues[row * BLUR_KERNEL_SIZE + column] =
                        (GAUSSIAN_WEIGHTS[row] * GAUSSIAN_WEIGHTS[column]) / GAUSSIAN_WEIGHT_SUM;
            }
        }
        return kernelValues;
    }
}
