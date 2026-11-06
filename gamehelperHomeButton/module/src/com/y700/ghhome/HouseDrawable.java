package com.y700.ghhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** 线条房子图标，纯代码画，不依赖任何资源，避免模块资源在宿主进程里取不到。 */
final class HouseDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int size;

    HouseDrawable(int color, int sizePx) {
        this.size = sizePx;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override
    public void draw(Canvas canvas) {
        int bw = getBounds().width() > 0 ? getBounds().width() : size;
        int bh = getBounds().height() > 0 ? getBounds().height() : size;
        if (bw <= 0 || bh <= 0) {
            return;
        }
        // 宿主的图标 png 自带留白，这里也把房子缩进到 56% 见方，视觉大小才和邻居一致
        float side = Math.min(bw, bh) * 0.56f;
        float ox = getBounds().left + (bw - side) / 2f;
        float oy = getBounds().top + (bh - side) / 2f;
        float w = side;
        float h = side;
        paint.setStrokeWidth(w * 0.095f);
        path.reset();
        // 屋顶
        path.moveTo(ox + w * 0.06f, oy + h * 0.52f);
        path.lineTo(ox + w * 0.50f, oy + h * 0.14f);
        path.lineTo(ox + w * 0.94f, oy + h * 0.52f);
        // 屋身
        path.moveTo(ox + w * 0.19f, oy + h * 0.47f);
        path.lineTo(ox + w * 0.19f, oy + h * 0.90f);
        path.lineTo(ox + w * 0.81f, oy + h * 0.90f);
        path.lineTo(ox + w * 0.81f, oy + h * 0.47f);
        // 门
        path.moveTo(ox + w * 0.41f, oy + h * 0.90f);
        path.lineTo(ox + w * 0.41f, oy + h * 0.64f);
        path.lineTo(ox + w * 0.59f, oy + h * 0.64f);
        path.lineTo(ox + w * 0.59f, oy + h * 0.90f);
        canvas.drawPath(path, paint);
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public int getIntrinsicWidth() {
        return size;
    }

    @Override
    public int getIntrinsicHeight() {
        return size;
    }
}
