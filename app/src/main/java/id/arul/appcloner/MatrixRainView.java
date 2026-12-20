package id.arul.appcloner;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Handler;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Hujan kode matrix animasi — overlay hijau terminal (#00FF41) di
 * header layar cloner. Pola yang sama dengan MatrixRainView di
 * AI Clone By Kaguya (kode kita sendiri, ditulis ulang untuk package
 * ini): kolom glif 0/1/hex jatuh perlahan, kepala terang, ekor meredup.
 *
 * Ringan: ~30 kolom, ~10 frame/detik, hanya menggambar saat view
 * benar-benar terlihat (getGlobalVisibleRect) dan berhenti total saat
 * dilepas dari window — tidak menguras baterai.
 *
 * Semua digambar runtime dengan Canvas — bukan gambar dari mana pun,
 * tanpa aset berhak cipta.
 */
public class MatrixRainView extends View {

    private static final String GLYPHS = "01ABCDEF$#%&";
    private static final long FRAME_MS = 100;
    private static final long IDLE_MS = 500;

    private static final int COLOR_HEAD = Color.parseColor("#00FF41");
    private static final int COLOR_NEAR = Color.parseColor("#2EE66B");
    private static final int COLOR_FAR = Color.parseColor("#0E7A3E");

    private final Random rnd = new Random(20261206);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler();
    private final List<Column> cols = new ArrayList<Column>();
    private final Rect visibleRect = new Rect();
    private boolean running = false;
    private float cellW;
    private float cellH;

    private static class Column {
        float x;
        float y;
        float speed;
        int len;
        char[] chars;
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (getGlobalVisibleRect(visibleRect)) {
                step();
                invalidate();
                handler.postDelayed(this, FRAME_MS);
            } else {
                handler.postDelayed(this, IDLE_MS);
            }
        }
    };

    public MatrixRainView(Context context) {
        super(context);
        init();
    }

    public MatrixRainView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        paint.setTypeface(Typeface.MONOSPACE);
        float textSize = 13 * getResources().getDisplayMetrics().scaledDensity;
        paint.setTextSize(textSize);
        cellW = paint.measureText("0") + 8;
        cellH = textSize * 1.5f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        cols.clear();
        if (w <= 0 || h <= 0) return;
        int n = Math.max(6, (int) (w / cellW));
        for (int i = 0; i < n; i++) {
            Column c = new Column();
            c.x = i * cellW + cellW / 2f;
            c.len = 5 + rnd.nextInt(9);
            c.chars = randomChars(c.len);
            c.speed = 2 + rnd.nextFloat() * 4;
            c.y = rnd.nextFloat() * (h + c.len * cellH) - c.len * cellH;
            cols.add(c);
        }
    }

    private char[] randomChars(int len) {
        char[] out = new char[len];
        for (int i = 0; i < len; i++) {
            out[i] = GLYPHS.charAt(rnd.nextInt(GLYPHS.length()));
        }
        return out;
    }

    private void step() {
        int h = getHeight();
        for (Column c : cols) {
            c.y += c.speed;
            if (rnd.nextInt(12) == 0) {
                c.chars[rnd.nextInt(c.len)] =
                        GLYPHS.charAt(rnd.nextInt(GLYPHS.length()));
            }
            if (c.y - c.len * cellH > h) {
                c.len = 5 + rnd.nextInt(9);
                c.chars = randomChars(c.len);
                c.speed = 2 + rnd.nextFloat() * 4;
                c.y = -rnd.nextFloat() * 120;
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        for (Column c : cols) {
            for (int i = 0; i < c.len; i++) {
                float y = c.y - i * cellH;
                if (y < -cellH || y > getHeight() + cellH) continue;
                float fade = 1f - (float) i / c.len;
                if (i == 0) {
                    paint.setColor(COLOR_HEAD);
                    paint.setAlpha(255);
                } else if (i < 3) {
                    paint.setColor(COLOR_NEAR);
                    paint.setAlpha((int) (200 * fade));
                } else {
                    paint.setColor(COLOR_FAR);
                    paint.setAlpha((int) (150 * fade));
                }
                canvas.drawText(String.valueOf(c.chars[i]), c.x, y, paint);
            }
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        handler.post(ticker);
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        handler.removeCallbacks(ticker);
        super.onDetachedFromWindow();
    }
}
