package app.lantern;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.widget.Button;

/** Lantern's colours and a plain button. */
final class Theme {
    static final int BG = Color.rgb(20, 22, 28);
    static final int CARD = Color.rgb(34, 37, 46);
    static final int FG = Color.rgb(236, 232, 222);
    static final int MUTED = Color.rgb(150, 156, 168);
    static final int ACCENT = Color.rgb(242, 170, 60);   // lantern amber

    static Button button(Context c, String text) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(BG);
        b.setTextSize(16);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ACCENT);
        bg.setCornerRadius(12 * c.getResources().getDisplayMetrics().density);
        b.setBackground(bg);
        return b;
    }

    private Theme() {}
}
