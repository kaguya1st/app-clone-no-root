package id.arul.appcloner;

import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Helper tampilan hacker (dipakai semua layar): warna, font monospace,
 * dan builder komponen supaya tiap layar konsisten — hitam pekat,
 * hijau terminal #00FF41, teks monospace, garis tipis hijau.
 * Teks utama selalu kontras tinggi (hijau terang / putih) di atas hitam.
 */
public final class Ui {

    public static final int BLACK = Color.parseColor("#000000");
    public static final int PANEL = Color.parseColor("#031007");
    public static final int GREEN = Color.parseColor("#00FF41");
    public static final int GREEN_DIM = Color.parseColor("#2EE66B");
    public static final int GREEN_DARK = Color.parseColor("#0E7A3E");
    public static final int WHITE = Color.parseColor("#E8FFF0");
    public static final int GRAY = Color.parseColor("#8FA898");
    public static final int RED = Color.parseColor("#FF5555");
    public static final int AMBER = Color.parseColor("#FFC24B");

    private Ui() {
    }

    public static int dp(android.content.Context ctx, int dp) {
        return (int) (dp * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Teks monospace hijau/putih, ukuran sp. */
    public static TextView text(android.content.Context ctx, String s, int sp, int color) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.MONOSPACE);
        return t;
    }

    /** Garis pemisah tipis hijau. */
    public static android.view.View divider(android.content.Context ctx) {
        android.view.View v = new android.view.View(ctx);
        v.setBackgroundColor(GREEN_DARK);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.setMargins(0, dp(ctx, 8), 0, dp(ctx, 8));
        v.setLayoutParams(lp);
        return v;
    }

    /** Header terminal: prompt ">_" + judul, monospace hijau terang. */
    public static TextView header(android.content.Context ctx, String title) {
        TextView t = text(ctx, ">_ " + title, 17, GREEN);
        t.setPadding(dp(ctx, 4), dp(ctx, 10), dp(ctx, 4), dp(ctx, 4));
        return t;
    }

    /** Label kecil abu-abu untuk field. */
    public static TextView label(android.content.Context ctx, String s) {
        TextView t = text(ctx, s, 12, GRAY);
        t.setPadding(0, dp(ctx, 10), 0, dp(ctx, 3));
        return t;
    }

    /** Tombol terminal: latar hijau gelap, teks hitam tebal, monospace. */
    public static android.widget.Button button(android.content.Context ctx, String s) {
        android.widget.Button b = new android.widget.Button(ctx);
        b.setText(s);
        b.setTextSize(14);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setTextColor(BLACK);
        b.setBackgroundColor(GREEN);
        b.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        b.setAllCaps(false);
        return b;
    }

    /** Tombol sekunder: garis hijau, teks hijau, latar transparan. */
    public static android.widget.Button buttonOutline(android.content.Context ctx, String s) {
        android.widget.Button b = new android.widget.Button(ctx);
        b.setText(s);
        b.setTextSize(13);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setTextColor(GREEN);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        b.setAllCaps(false);
        return b;
    }

    /** EditText terminal: latar panel gelap, teks hijau terang, monospace. */
    public static android.widget.EditText input(android.content.Context ctx, String hint) {
        android.widget.EditText e = new android.widget.EditText(ctx);
        e.setHint(hint);
        e.setHintTextColor(GRAY);
        e.setTextColor(WHITE);
        e.setTypeface(Typeface.MONOSPACE);
        e.setTextSize(14);
        e.setBackgroundColor(PANEL);
        e.setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10));
        return e;
    }

    /** Baris tombol horizontal dengan jarak. */
    public static LinearLayout row(android.content.Context ctx) {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(ctx, 4), 0, dp(ctx, 4));
        r.setLayoutParams(lp);
        return r;
    }
}
