package app.lantern;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * The game screen and the touch controls. The picture is scaled to fit (above the controls in
 * portrait, centred in landscape). Buttons are placed by fractions of the view, separately for
 * portrait and landscape, and can be dragged and resized in edit mode (saved in Settings).
 */
class GameView extends View {
    interface Listener {
        void onMenu();
        void onFastForward(boolean down);
        void onEditDone();
    }

    /** A touch button: its centre (fractions of the view) and size (a fraction of the short side). */
    static final class Btn {
        final String id, label;
        final int mask;        // Core button bits (0: a special button)
        float x, y, size;
        final boolean round, dpad;

        Btn(String id, String label, int mask, float x, float y, float size, boolean round, boolean dpad) {
            this.id = id; this.label = label; this.mask = mask;
            this.x = x; this.y = y; this.size = size; this.round = round; this.dpad = dpad;
        }
    }

    final Bitmap bitmap = Bitmap.createBitmap(256, 224, Bitmap.Config.ARGB_8888);
    final Object frameLock = new Object();
    volatile int frameW = 240, frameH = 160;

    private final Settings settings;
    private final Listener listener;
    private final List<Btn> buttons = new ArrayList<>();
    private final Paint pic = new Paint(), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            line = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF screen = new RectF();
    private final Rect src = new Rect();
    private volatile int touchMask;
    private int lastMask;
    private boolean fastDown;
    private boolean editing;
    private Btn selected, dragging;
    private float dragDx, dragDy;
    private boolean landscape;
    private final RectF[] toolbar = { new RectF(), new RectF(), new RectF(), new RectF() };
    private static final String[] TOOLS = { "Smaller", "Bigger", "Reset", "Done" };

    GameView(Context c, Settings settings, Listener listener) {
        super(c);
        this.settings = settings;
        this.listener = listener;
        setBackgroundColor(Color.BLACK);
        line.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
    }

    int touchMask() { return touchMask; }

    private volatile int batteryLevel = -1;   // percent, -1: unknown
    private volatile boolean charging;

    void setBattery(int level, boolean charging) {
        batteryLevel = level;
        this.charging = charging;
        postInvalidate();
    }

    void setEditing(boolean on) {
        editing = on;
        selected = null;
        invalidate();
    }

    // ---- layout ----------------------------------------------------------------------------
    private String layoutKey() { return landscape ? "land2" : "port2"; }   // (2: the bigger START/SELECT/fast-forward of 0.2)

    private void defaults() {
        buttons.clear();
        if (landscape) {
            buttons.add(new Btn("dpad", "", 0, 0.12f, 0.62f, 0.42f, true, true));
            buttons.add(new Btn("a", "A", Core.A, 0.92f, 0.55f, 0.17f, true, false));
            buttons.add(new Btn("b", "B", Core.B, 0.81f, 0.72f, 0.17f, true, false));
            buttons.add(new Btn("l", "L", Core.L, 0.07f, 0.12f, 0.14f, false, false));
            buttons.add(new Btn("r", "R", Core.R, 0.93f, 0.12f, 0.14f, false, false));
            buttons.add(new Btn("select", "SELECT", Core.SELECT, 0.39f, 0.91f, 0.17f, false, false));
            buttons.add(new Btn("start", "START", Core.START, 0.61f, 0.91f, 0.17f, false, false));
            buttons.add(new Btn("fast", ">>", 0, 0.26f, 0.09f, 0.17f, false, false));
            buttons.add(new Btn("menu", "MENU", 0, 0.74f, 0.09f, 0.17f, false, false));
            buttons.add(new Btn("battery", "", 0, 0.50f, 0.07f, 0.09f, true, false));
        } else {
            buttons.add(new Btn("dpad", "", 0, 0.24f, 0.70f, 0.40f, true, true));
            buttons.add(new Btn("a", "A", Core.A, 0.86f, 0.66f, 0.17f, true, false));
            buttons.add(new Btn("b", "B", Core.B, 0.68f, 0.73f, 0.17f, true, false));
            buttons.add(new Btn("l", "L", Core.L, 0.10f, 0.47f, 0.13f, false, false));
            buttons.add(new Btn("r", "R", Core.R, 0.90f, 0.47f, 0.13f, false, false));
            buttons.add(new Btn("select", "SELECT", Core.SELECT, 0.33f, 0.91f, 0.18f, false, false));
            buttons.add(new Btn("start", "START", Core.START, 0.67f, 0.91f, 0.18f, false, false));
            buttons.add(new Btn("fast", ">>", 0, 0.36f, 0.47f, 0.17f, false, false));
            buttons.add(new Btn("menu", "MENU", 0, 0.64f, 0.47f, 0.17f, false, false));
            buttons.add(new Btn("battery", "", 0, 0.90f, 0.035f, 0.085f, true, false));
        }
    }

    private void loadLayout() {
        defaults();
        String saved = settings.layout(layoutKey());
        if (saved == null)
            return;
        for (String part : saved.split(";")) {
            String[] f = part.split(",");
            if (f.length != 4)
                continue;
            for (Btn b : buttons)
                if (b.id.equals(f[0])) {
                    try {
                        b.x = Float.parseFloat(f[1]);
                        b.y = Float.parseFloat(f[2]);
                        b.size = Float.parseFloat(f[3]);
                    } catch (NumberFormatException ignored) {
                    }
                }
        }
    }

    private void saveLayout() {
        StringBuilder sb = new StringBuilder();
        for (Btn b : buttons)
            sb.append(b.id).append(',').append(b.x).append(',').append(b.y).append(',').append(b.size).append(';');
        settings.layout(layoutKey(), sb.toString());
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        landscape = w > h;
        loadLayout();
        float unit = Math.min(w, h);
        float bw = unit * 0.2f, bh = unit * 0.09f, gap = unit * 0.02f;
        float left = (w - (bw * 4 + gap * 3)) / 2;
        for (int i = 0; i < 4; i++)
            toolbar[i].set(left + i * (bw + gap), gap, left + i * (bw + gap) + bw, gap + bh);
    }

    // ---- drawing ---------------------------------------------------------------------------
    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        int fw = frameW, fh = frameH;
        float avail = landscape ? h : h * 0.42f;
        float scale = Math.min(w / (float) fw, avail / (float) fh);
        float sw = fw * scale, sh = fh * scale;
        float top = landscape ? (h - sh) / 2 : Math.max(0, (avail - sh) / 2);
        screen.set((w - sw) / 2, top, (w + sw) / 2, top + sh);
        src.set(0, 0, fw, fh);
        pic.setFilterBitmap(settings.smooth());
        synchronized (frameLock) {
            c.drawBitmap(bitmap, src, screen, pic);
        }
        drawButtons(c, w, h);
        if (editing)
            drawToolbar(c);
    }

    private void drawButtons(Canvas c, int w, int h) {
        float unit = Math.min(w, h);
        int alpha = editing ? 200 : Math.round(settings.opacity() * 2.55f);
        int mask = touchMask;
        for (Btn b : buttons) {
            float cx = b.x * w, cy = b.y * h, r = b.size * unit / 2;
            if ("battery".equals(b.id)) {
                if (settings.showBattery() || editing)
                    drawBattery(c, cx, cy, r, b == selected);
                continue;
            }
            if (!settings.showTouch() && !editing && !"menu".equals(b.id))
                continue;
            boolean down = b.mask != 0 && (mask & b.mask) != 0 || "fast".equals(b.id) && fastDown;
            fill.setColor(down ? Theme.ACCENT : Color.rgb(60, 64, 76));
            fill.setAlpha(alpha);
            line.setColor(b == selected ? Theme.ACCENT : Color.WHITE);
            line.setAlpha(editing ? 255 : alpha);
            line.setStrokeWidth(b == selected ? unit * 0.008f : unit * 0.004f);
            if (b.dpad) {
                drawDpad(c, cx, cy, r, mask, alpha);
                if (editing)
                    c.drawCircle(cx, cy, r, line);
            } else if (b.round) {
                c.drawCircle(cx, cy, r, fill);
                c.drawCircle(cx, cy, r, line);
            } else {
                RectF rr = new RectF(cx - r, cy - r * 0.42f, cx + r, cy + r * 0.42f);
                c.drawRoundRect(rr, r * 0.4f, r * 0.4f, fill);
                c.drawRoundRect(rr, r * 0.4f, r * 0.4f, line);
            }
            if (!b.label.isEmpty()) {
                text.setColor(Color.WHITE);
                text.setAlpha(editing ? 255 : Math.min(255, alpha + 60));
                text.setTextSize(b.round ? r * 0.8f : r * 0.42f);
                c.drawText(b.label, cx, cy - (text.descent() + text.ascent()) / 2, text);
            }
        }
    }

    /**
     * The battery gauge: a ball that fills from the bottom with the charge (green, amber below
     * 50%, red below 20%), a band across its middle and a button in the centre that lights up
     * while charging; the percentage beside it.
     */
    private void drawBattery(Canvas c, float cx, float cy, float r, boolean sel) {
        int level = batteryLevel;
        float f = level < 0 ? 0 : level / 100f;
        int colour = level < 20 ? Color.rgb(226, 74, 60) : level < 50 ? Theme.ACCENT : Color.rgb(96, 196, 112);
        fill.setColor(Color.rgb(28, 30, 38));
        fill.setAlpha(230);
        c.drawCircle(cx, cy, r, fill);
        c.save();
        c.clipRect(cx - r, cy + r - 2 * r * f, cx + r, cy + r);
        fill.setColor(colour);
        fill.setAlpha(255);
        c.drawCircle(cx, cy, r, fill);
        c.restore();
        line.setColor(sel ? Theme.ACCENT : Color.rgb(236, 232, 222));
        line.setAlpha(255);
        line.setStrokeWidth(r * 0.12f);
        c.drawCircle(cx, cy, r, line);
        c.drawLine(cx - r, cy, cx + r, cy, line);                    // the band
        fill.setColor(charging ? Theme.ACCENT : Color.rgb(236, 232, 222));
        c.drawCircle(cx, cy, r * 0.32f, fill);                       // the button
        line.setStrokeWidth(r * 0.1f);
        line.setColor(Color.rgb(28, 30, 38));
        c.drawCircle(cx, cy, r * 0.32f, line);
        text.setColor(Color.rgb(236, 232, 222));
        text.setAlpha(255);
        text.setTextSize(r * 0.95f);
        String pct = level < 0 ? "--%" : level + "%";
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText(pct, cx - r * 1.25f, cy - (text.descent() + text.ascent()) / 2, text);
        text.setTextAlign(Paint.Align.CENTER);
    }

    private void drawDpad(Canvas c, float cx, float cy, float r, int mask, int alpha) {
        float arm = r * 0.36f;
        int[][] dirs = { { 0, -1, Core.UP }, { 0, 1, Core.DOWN }, { -1, 0, Core.LEFT }, { 1, 0, Core.RIGHT } };
        fill.setColor(Color.rgb(60, 64, 76));
        fill.setAlpha(alpha);
        c.drawRect(cx - arm, cy - r, cx + arm, cy + r, fill);
        c.drawRect(cx - r, cy - arm, cx + r, cy + arm, fill);
        for (int[] d : dirs) {
            if ((mask & d[2]) == 0)
                continue;
            fill.setColor(Theme.ACCENT);
            fill.setAlpha(alpha);
            float x0 = d[0] == 0 ? cx - arm : (d[0] < 0 ? cx - r : cx + arm);
            float x1 = d[0] == 0 ? cx + arm : (d[0] < 0 ? cx - arm : cx + r);
            float y0 = d[1] == 0 ? cy - arm : (d[1] < 0 ? cy - r : cy + arm);
            float y1 = d[1] == 0 ? cy + arm : (d[1] < 0 ? cy - arm : cy + r);
            c.drawRect(x0, y0, x1, y1, fill);
        }
    }

    private void drawToolbar(Canvas c) {
        float unit = Math.min(getWidth(), getHeight());
        for (int i = 0; i < 4; i++) {
            fill.setColor(i == 3 ? Theme.ACCENT : Theme.CARD);
            fill.setAlpha(240);
            c.drawRoundRect(toolbar[i], unit * 0.02f, unit * 0.02f, fill);
            text.setColor(i == 3 ? Theme.BG : Theme.FG);
            text.setAlpha(255);
            text.setTextSize(unit * 0.04f);
            c.drawText(TOOLS[i], toolbar[i].centerX(),
                    toolbar[i].centerY() - (text.descent() + text.ascent()) / 2, text);
        }
        text.setColor(Theme.MUTED);
        text.setTextSize(unit * 0.035f);
        c.drawText("Drag a button to move it; select it, then Smaller or Bigger",
                getWidth() / 2f, toolbar[0].bottom + unit * 0.06f, text);
    }

    // ---- touch -----------------------------------------------------------------------------
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (editing)
            return editTouch(e);
        int w = getWidth(), h = getHeight();
        float unit = Math.min(w, h);
        int mask = 0;
        boolean fast = false, menu = false;
        int action = e.getActionMasked();
        for (int i = 0; i < e.getPointerCount(); i++) {
            if ((action == MotionEvent.ACTION_POINTER_UP && i == e.getActionIndex())
                    || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                continue;
            float px = e.getX(i), py = e.getY(i);
            for (Btn b : buttons) {
                if ("battery".equals(b.id) || !settings.showTouch() && !"menu".equals(b.id))
                    continue;
                float cx = b.x * w, cy = b.y * h, r = b.size * unit / 2;
                float dx = px - cx, dy = py - cy;
                if (b.dpad) {
                    if (dx * dx + dy * dy > r * r * 1.6f)
                        continue;
                    double ang = Math.toDegrees(Math.atan2(dy, dx));
                    if (Math.hypot(dx, dy) < r * 0.15f)
                        continue;   // dead zone in the middle
                    if (ang > -67.5 && ang < 67.5) mask |= Core.RIGHT;
                    if (ang > 22.5 && ang < 157.5) mask |= Core.DOWN;
                    if (ang > 112.5 || ang < -112.5) mask |= Core.LEFT;
                    if (ang > -157.5 && ang < -22.5) mask |= Core.UP;
                } else if (Math.abs(dx) <= r * 1.1f && Math.abs(dy) <= (b.round ? r * 1.1f : r * 0.6f)) {
                    mask |= b.mask;
                    if ("fast".equals(b.id)) fast = true;
                    if ("menu".equals(b.id)) menu = true;
                }
            }
        }
        if ((mask & ~lastMask) != 0 && settings.vibrate())
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        lastMask = mask;
        touchMask = mask;
        if (fast != fastDown) {
            fastDown = fast;
            listener.onFastForward(fast);
        }
        if (menu && action != MotionEvent.ACTION_MOVE)
            listener.onMenu();
        invalidate();
        return true;
    }

    private boolean editTouch(MotionEvent e) {
        int w = getWidth(), h = getHeight();
        float unit = Math.min(w, h);
        float px = e.getX(), py = e.getY();
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            for (int i = 0; i < 4; i++)
                if (toolbar[i].contains(px, py)) {
                    tool(i);
                    return true;
                }
            dragging = null;
            for (Btn b : buttons) {
                float r = b.size * unit / 2;
                if (Math.hypot(px - b.x * w, py - b.y * h) <= r * 1.1f) {
                    dragging = b;
                    selected = b;
                    dragDx = b.x * w - px;
                    dragDy = b.y * h - py;
                }
            }
            break;
        case MotionEvent.ACTION_MOVE:
            if (dragging != null) {
                dragging.x = Math.max(0f, Math.min(1f, (px + dragDx) / w));
                dragging.y = Math.max(0f, Math.min(1f, (py + dragDy) / h));
            }
            break;
        case MotionEvent.ACTION_UP:
            dragging = null;
            saveLayout();
            break;
        }
        invalidate();
        return true;
    }

    private void tool(int i) {
        switch (i) {
        case 0:
        case 1:
            if (selected != null) {
                selected.size = Math.max(0.06f, Math.min(0.6f, selected.size * (i == 0 ? 0.88f : 1.14f)));
                saveLayout();
            }
            break;
        case 2:
            settings.layout(layoutKey(), null);
            loadLayout();
            selected = null;
            break;
        case 3:
            saveLayout();
            setEditing(false);
            listener.onEditDone();
            break;
        }
        invalidate();
    }
}
