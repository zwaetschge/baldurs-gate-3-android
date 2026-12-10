package ch.plum.bg3;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import java.util.Locale;

/**
 * Full translucent virtual gamepad overlay for Baldur's Gate 3:
 *  - Mode toggle from Launcher: Auto (auto-hides on physical gamepad), Always On, or Off.
 *  - Complete controls: Left & Right floating-origin joysticks, L1/L2/R1/R2 shoulders & triggers,
 *    D-Pad (Up/Down/Left/Right), A/B/X/Y, L3/R3, Back & Start.
 *  - True per-pointer multi-touch (never leaves stuck buttons, never swallows menu taps outside controls).
 *  - Built-in in-game Layout Edit Mode (drag any control or cluster to reposition, saved across sessions).
 */
public class PadView extends View {
    public static final int MODE_AUTO = 0;
    public static final int MODE_ALWAYS_ON = 1;
    public static final int MODE_OFF = 2;

    private static final int GRP_LSTICK = 0;
    private static final int GRP_RSTICK = 1;
    private static final int GRP_ABXY   = 2;
    private static final int GRP_DPAD   = 3;
    private static final int GRP_L2     = 4;
    private static final int GRP_L1     = 5;
    private static final int GRP_R1     = 6;
    private static final int GRP_R2     = 7;
    private static final int GRP_L3     = 8;
    private static final int GRP_R3     = 9;
    private static final int GRP_BACK   = 10;
    private static final int GRP_START  = 11;
    private static final int GRP_COUNT  = 12;

    private static final String[] GRP_KEYS = {
        "lstick", "rstick", "abxy", "dpad",
        "l2", "l1", "r1", "r2", "l3", "r3", "back", "start"
    };

    private static final float[] DEF_NX = {
        0.135f, /* LSTICK */
        0.745f, /* RSTICK */
        0.880f, /* ABXY */
        0.115f, /* DPAD */
        0.062f, /* L2 */
        0.178f, /* L1 */
        0.822f, /* R1 */
        0.938f, /* R2 */
        0.245f, /* L3 */
        0.860f, /* R3 */
        0.410f, /* BACK */
        0.500f  /* START */
    };
    private static final float[] DEF_NY = {
        0.770f, /* LSTICK */
        0.800f, /* RSTICK */
        0.545f, /* ABXY */
        0.440f, /* DPAD */
        0.135f, /* L2 */
        0.135f, /* L1 */
        0.135f, /* R1 */
        0.135f, /* R2 */
        0.865f, /* L3 */
        0.865f, /* R3 */
        0.075f, /* BACK */
        0.075f  /* START */
    };

    /* Concrete touch targets (buttons, triggers, sticks, edit pills). */
    private static final int ACT_NONE   = -1;
    private static final int ACT_LSTICK = 100;
    private static final int ACT_RSTICK = 101;
    private static final int ACT_L2     = 102;
    private static final int ACT_R2     = 103;
    private static final int ACT_EDIT   = 104;
    private static final int ACT_RESET  = 105;
    /* 0..14 map directly to SDL_GameControllerButton indices! */

    private static final float[] SCALE_STEPS = { 0.80f, 1.00f, 1.20f, 1.40f };
    private static final float[] OPACITY_STEPS = { 0.30f, 0.50f, 0.75f, 1.00f };
    private static final float[] ZONE_STEPS = { 1.0f, 1.5f, 2.0f, 2.5f };

    private final float[] grpNx = new float[GRP_COUNT];
    private final float[] grpNy = new float[GRP_COUNT];

    private int padMode = MODE_AUTO;
    private boolean hiddenByHardware = false;
    private boolean editMode = false;
    private boolean touchMouseEnabled = true;
    private float padScale = 1.0f;
    private float padOpacity = 1.0f;
    private float stickZoneMul = 1.0f;
    private int dragPtr = -1;
    private int dragGrp = -1;

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zonePreviewPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bannerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final RectF rcDone = new RectF();
    private final RectF rcReset = new RectF();
    private final RectF rcTouchMouse = new RectF();
    private final RectF rcSize = new RectF();
    private final RectF rcOpacity = new RectF();
    private final RectF rcZone = new RectF();

    /* Per-pointer tracking for multi-touch safety. */
    private static final int MAX_PTRS = 16;
    private final int[] ptrIds = new int[MAX_PTRS];
    private final int[] ptrActs = new int[MAX_PTRS];
    private int ptrCount = 0;

    /* Floating-origin stick state (touch-down point inside stick zone becomes center). */
    private int lStickPtr = -1;
    private float lOriginX, lOriginY, lDx, lDy;
    private int rStickPtr = -1;
    private float rOriginX, rOriginY, rDx, rDy;

    /* Active button/trigger bitmask for visual pressed feedback. */
    private int pressedBtnMask = 0;
    private boolean l2Pressed = false;
    private boolean r2Pressed = false;

    private final String strEdit;
    private final String strDone;
    private final String strReset;
    private final String strEditHint;
    private final String strOn;
    private final String strOff;

    public PadView(Context ctx) {
        super(ctx);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(3f);
        ringPaint.setColor(Color.argb(125, 230, 194, 122));

        ringActivePaint.setStyle(Paint.Style.STROKE);
        ringActivePaint.setStrokeWidth(4.5f);
        ringActivePaint.setColor(Color.argb(235, 255, 224, 150));

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(Color.argb(65, 18, 16, 24));

        fillActivePaint.setStyle(Paint.Style.FILL);
        fillActivePaint.setColor(Color.argb(145, 180, 142, 74));

        editPaint.setStyle(Paint.Style.STROKE);
        editPaint.setStrokeWidth(3.5f);
        editPaint.setColor(Color.argb(220, 110, 200, 255));

        zonePreviewPaint.setStyle(Paint.Style.STROKE);
        zonePreviewPaint.setStrokeWidth(2.5f);
        zonePreviewPaint.setColor(Color.argb(150, 110, 215, 255));
        zonePreviewPaint.setPathEffect(new DashPathEffect(new float[] { 12f, 10f }, 0f));

        panelFillPaint.setStyle(Paint.Style.FILL);
        panelFillPaint.setColor(Color.argb(215, 22, 26, 38));

        panelActivePaint.setStyle(Paint.Style.FILL);
        panelActivePaint.setColor(Color.argb(220, 42, 86, 124));

        panelTextPaint.setColor(Color.argb(245, 245, 238, 220));
        panelTextPaint.setTextAlign(Paint.Align.CENTER);
        panelTextPaint.setTextSize(22f);

        bannerPaint.setStyle(Paint.Style.FILL);
        bannerPaint.setColor(Color.argb(190, 20, 24, 34));

        textPaint.setColor(Color.argb(215, 245, 232, 200));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(30f);

        smallTextPaint.setColor(Color.argb(215, 245, 232, 200));
        smallTextPaint.setTextAlign(Paint.Align.CENTER);
        smallTextPaint.setTextSize(22f);

        strEdit = ctx.getString(R.string.pad_edit);
        strDone = ctx.getString(R.string.pad_done);
        strReset = ctx.getString(R.string.pad_reset);
        strEditHint = ctx.getString(R.string.pad_edit_hint);
        strOn = ctx.getString(R.string.state_on);
        strOff = ctx.getString(R.string.state_off);

        loadLayout();
    }

    public boolean isTouchMouseEnabled() {
        return touchMouseEnabled;
    }

    public void setPadMode(int mode) {
        padMode = mode;
        if (mode == MODE_OFF) {
            releaseAllInputs();
            setVisibility(GONE);
        } else if (mode == MODE_ALWAYS_ON) {
            hiddenByHardware = false;
            setVisibility(VISIBLE);
            invalidate();
        } else {
            setVisibility(hiddenByHardware ? GONE : VISIBLE);
        }
    }

    public void hideForHardwarePad() {
        if (padMode != MODE_AUTO) return;
        if (!hiddenByHardware) {
            releaseAllInputs();
            hiddenByHardware = true;
            setVisibility(GONE);
        }
    }

    private boolean isOverlayActive() {
        if (padMode == MODE_OFF) return false;
        if (padMode == MODE_AUTO && hiddenByHardware) return false;
        return getVisibility() == VISIBLE;
    }

    private void loadLayout() {
        SharedPreferences sp = getContext().getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE);
        for (int i = 0; i < GRP_COUNT; i++) {
            grpNx[i] = clamp(sp.getFloat("pad_pos_" + GRP_KEYS[i] + "_x", DEF_NX[i]), 0.04f, 0.96f);
            grpNy[i] = clamp(sp.getFloat("pad_pos_" + GRP_KEYS[i] + "_y", DEF_NY[i]), 0.05f, 0.95f);
        }
        padScale = clamp(sp.getFloat("pad_scale", 1.0f), 0.70f, 1.50f);
        padOpacity = clamp(sp.getFloat("pad_opacity", 1.0f), 0.25f, 1.00f);
        stickZoneMul = clamp(sp.getFloat("pad_stick_zone", 1.0f), 1.0f, 2.5f);
        touchMouseEnabled = sp.getBoolean(Launcher.PREF_TOUCH_MOUSE, true);
    }

    private void saveLayout() {
        SharedPreferences.Editor ed = getContext().getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE).edit();
        for (int i = 0; i < GRP_COUNT; i++) {
            ed.putFloat("pad_pos_" + GRP_KEYS[i] + "_x", grpNx[i]);
            ed.putFloat("pad_pos_" + GRP_KEYS[i] + "_y", grpNy[i]);
        }
        ed.putFloat("pad_scale", padScale);
        ed.putFloat("pad_opacity", padOpacity);
        ed.putFloat("pad_stick_zone", stickZoneMul);
        ed.putBoolean(Launcher.PREF_TOUCH_MOUSE, touchMouseEnabled);
        ed.apply();
    }

    private void resetLayout() {
        System.arraycopy(DEF_NX, 0, grpNx, 0, GRP_COUNT);
        System.arraycopy(DEF_NY, 0, grpNy, 0, GRP_COUNT);
        padScale = 1.0f;
        padOpacity = 1.0f;
        stickZoneMul = 1.0f;
        saveLayout();
        invalidate();
    }

    private static float nextStep(float cur, float[] steps) {
        int best = 0;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < steps.length; i++) {
            float d = Math.abs(steps[i] - cur);
            if (d < bestDiff) { bestDiff = d; best = i; }
        }
        return steps[(best + 1) % steps.length];
    }

    private void applyControlOpacity(float alphaScale) {
        float a = clamp(alphaScale, 0.20f, 1.0f);
        ringPaint.setAlpha(Math.round(125 * a));
        ringActivePaint.setAlpha(Math.round(235 * a));
        fillPaint.setAlpha(Math.round(65 * a));
        fillActivePaint.setAlpha(Math.round(145 * a));
        textPaint.setAlpha(Math.round(215 * a));
        smallTextPaint.setAlpha(Math.round(215 * a));
    }

    private void computeEditPanelRects(int w, int h, float uiR) {
        float ph = Math.max(36f, uiR * 0.44f);
        float gap = Math.max(10f, uiR * 0.14f);
        float row1Y = h * 0.145f;
        float row2Y = row1Y + ph + gap;

        /* Row 1: Done | Reset | Touch Mouse: On/Off */
        float wDone = Math.max(104f, uiR * 1.10f);
        float wReset = Math.max(104f, uiR * 1.10f);
        float wTm = Math.max(210f, uiR * 2.45f);
        float tot1 = wDone + wReset + wTm + gap * 2f;
        float x1 = (w - tot1) * 0.5f;
        rcDone.set(x1, row1Y, x1 + wDone, row1Y + ph);
        rcReset.set(rcDone.right + gap, row1Y, rcDone.right + gap + wReset, row1Y + ph);
        rcTouchMouse.set(rcReset.right + gap, row1Y, rcReset.right + gap + wTm, row1Y + ph);

        /* Row 2: Size | Opacity | Stick Zone */
        float wOpt = Math.max(155f, Math.min(uiR * 2.05f, (w * 0.88f - gap * 2f) / 3f));
        float tot2 = wOpt * 3f + gap * 2f;
        float x2 = (w - tot2) * 0.5f;
        rcSize.set(x2, row2Y, x2 + wOpt, row2Y + ph);
        rcOpacity.set(rcSize.right + gap, row2Y, rcSize.right + gap + wOpt, row2Y + ph);
        rcZone.set(rcOpacity.right + gap, row2Y, rcOpacity.right + gap + wOpt, row2Y + ph);
    }

    private void drawPanelPill(Canvas c, RectF rc, String label, boolean active) {
        float rad = rc.height() * 0.45f;
        c.drawRoundRect(rc, rad, rad, active ? panelActivePaint : panelFillPaint);
        c.drawRoundRect(rc, rad, rad, editPaint);
        c.drawText(label, rc.centerX(), rc.centerY() + panelTextPaint.getTextSize() * 0.35f, panelTextPaint);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private float baseRadius(int w, int h) {
        return Math.min(w, h) * 0.115f;
    }

    private float gx(int grp, int w) { return grpNx[grp] * w; }
    private float gy(int grp, int h) { return grpNy[grp] * h; }

    @Override
    protected void onDraw(Canvas c) {
        if (!isOverlayActive()) return;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float uiR = baseRadius(w, h);
        float r = uiR * padScale;
        textPaint.setTextSize(Math.max(18f, r * 0.28f));
        smallTextPaint.setTextSize(Math.max(14f, r * 0.20f));
        panelTextPaint.setTextSize(Math.max(16f, uiR * 0.19f));
        applyControlOpacity(padOpacity);

        /* Floating stick touch-zone preview rings while editing layout */
        if (editMode) {
            c.drawCircle(gx(GRP_LSTICK, w), gy(GRP_LSTICK, h), r * 1.32f * stickZoneMul, zonePreviewPaint);
            c.drawCircle(gx(GRP_RSTICK, w), gy(GRP_RSTICK, h), r * 1.22f * stickZoneMul, zonePreviewPaint);
        }

        /* Left & Right Sticks (show floating origin while touched) */
        drawStick(c, gx(GRP_LSTICK, w), gy(GRP_LSTICK, h), r, lStickPtr != -1, lOriginX, lOriginY, lDx, lDy, "L");
        drawStick(c, gx(GRP_RSTICK, w), gy(GRP_RSTICK, h), r * 0.90f, rStickPtr != -1, rOriginX, rOriginY, rDx, rDy, "R");

        /* Face buttons (A/B/X/Y) */
        float br = r * 0.37f;
        float bx = gx(GRP_ABXY, w), by = gy(GRP_ABXY, h);
        float bStep = br * 1.54f;
        drawCircleBtn(c, bx, by + bStep, br, "A", (pressedBtnMask & (1 << 0)) != 0);
        drawCircleBtn(c, bx + bStep, by, br, "B", (pressedBtnMask & (1 << 1)) != 0);
        drawCircleBtn(c, bx - bStep, by, br, "X", (pressedBtnMask & (1 << 2)) != 0);
        drawCircleBtn(c, bx, by - bStep, br, "Y", (pressedBtnMask & (1 << 3)) != 0);

        /* Compact D-Pad (Jump / Stealth / Target Left / Target Right) */
        float dr = r * 0.31f;
        float dx = gx(GRP_DPAD, w), dy = gy(GRP_DPAD, h);
        float dStep = dr * 1.56f;
        drawCircleBtn(c, dx, dy - dStep, dr, "▲", (pressedBtnMask & (1 << 11)) != 0);
        drawCircleBtn(c, dx, dy + dStep, dr, "▼", (pressedBtnMask & (1 << 12)) != 0);
        drawCircleBtn(c, dx - dStep, dy, dr, "◀", (pressedBtnMask & (1 << 13)) != 0);
        drawCircleBtn(c, dx + dStep, dy, dr, "▶", (pressedBtnMask & (1 << 14)) != 0);

        /* Shoulders & Triggers (L2 / L1 / R1 / R2) */
        float pw = r * 0.64f, ph = r * 0.35f;
        drawPillBtn(c, gx(GRP_L2, w), gy(GRP_L2, h), pw, ph, "L2", l2Pressed);
        drawPillBtn(c, gx(GRP_L1, w), gy(GRP_L1, h), pw, ph, "L1", (pressedBtnMask & (1 << 9)) != 0);
        drawPillBtn(c, gx(GRP_R1, w), gy(GRP_R1, h), pw, ph, "R1", (pressedBtnMask & (1 << 10)) != 0);
        drawPillBtn(c, gx(GRP_R2, w), gy(GRP_R2, h), pw, ph, "R2", r2Pressed);

        /* Stick clicks (L3 = cursor toggle, R3 = highlight interactables) */
        float sr = r * 0.31f;
        drawCircleBtn(c, gx(GRP_L3, w), gy(GRP_L3, h), sr, "L3", (pressedBtnMask & (1 << 7)) != 0);
        drawCircleBtn(c, gx(GRP_R3, w), gy(GRP_R3, h), sr, "R3", (pressedBtnMask & (1 << 8)) != 0);

        /* Top-center system pills (Back / Start / Layout Edit) */
        float mpw = r * 0.56f, mph = r * 0.27f;
        drawPillBtn(c, gx(GRP_BACK, w), gy(GRP_BACK, h), mpw, mph, "BACK", (pressedBtnMask & (1 << 4)) != 0);
        drawPillBtn(c, gx(GRP_START, w), gy(GRP_START, h), mpw, mph, "MENU", (pressedBtnMask & (1 << 6)) != 0);

        if (!editMode) {
            float editCx = w * 0.590f, editCy = h * 0.075f;
            float eW = uiR * 0.56f, eH = uiR * 0.27f;
            drawPillBtn(c, editCx, editCy, eW, eH, strEdit, false);
        } else {
            computeEditPanelRects(w, h, uiR);
            drawPanelPill(c, rcDone, strDone, true);
            drawPanelPill(c, rcReset, strReset, false);
            String tmLbl = getContext().getString(R.string.pad_touch_mouse, touchMouseEnabled ? strOn : strOff);
            drawPanelPill(c, rcTouchMouse, tmLbl, touchMouseEnabled);

            String szLbl = getContext().getString(R.string.pad_size, Math.round(padScale * 100f));
            String opLbl = getContext().getString(R.string.pad_opacity, Math.round(padOpacity * 100f));
            String znLbl = getContext().getString(R.string.pad_stick_zone,
                    String.format(Locale.US, "%.1f×", stickZoneMul));
            drawPanelPill(c, rcSize, szLbl, false);
            drawPanelPill(c, rcOpacity, opLbl, false);
            drawPanelPill(c, rcZone, znLbl, false);

            /* Hint banner below the 2-row control bar */
            float bw = Math.min(w * 0.80f, uiR * 6.2f);
            float bh = uiR * 0.36f;
            float topY = rcSize.bottom + Math.max(8f, uiR * 0.10f);
            tmpRect.set(w * 0.5f - bw * 0.5f, topY, w * 0.5f + bw * 0.5f, topY + bh);
            c.drawRoundRect(tmpRect, bh * 0.4f, bh * 0.4f, bannerPaint);
            c.drawRoundRect(tmpRect, bh * 0.4f, bh * 0.4f, editPaint);
            c.drawText(strEditHint, w * 0.5f, tmpRect.centerY() + panelTextPaint.getTextSize() * 0.35f, panelTextPaint);
        }
    }

    private void drawStick(Canvas c, float cx, float cy, float r, boolean active,
                           float ox, float oy, float dx, float dy, String lbl) {
        float baseX = active ? ox : cx;
        float baseY = active ? oy : cy;
        c.drawCircle(baseX, baseY, r, active ? fillPaint : fillPaint);
        c.drawCircle(baseX, baseY, r, editMode ? editPaint : (active ? ringActivePaint : ringPaint));
        float kx = baseX + dx * r * 0.62f;
        float ky = baseY + dy * r * 0.62f;
        c.drawCircle(kx, ky, r * 0.38f, active ? fillActivePaint : fillPaint);
        c.drawCircle(kx, ky, r * 0.38f, active ? ringActivePaint : ringPaint);
        c.drawText(lbl, kx, ky + smallTextPaint.getTextSize() * 0.35f, smallTextPaint);
    }

    private void drawCircleBtn(Canvas c, float cx, float cy, float r, String label, boolean active) {
        c.drawCircle(cx, cy, r, active ? fillActivePaint : fillPaint);
        c.drawCircle(cx, cy, r, editMode ? editPaint : (active ? ringActivePaint : ringPaint));
        Paint tp = (label.length() > 1) ? smallTextPaint : textPaint;
        c.drawText(label, cx, cy + tp.getTextSize() * 0.35f, tp);
    }

    private void drawPillBtn(Canvas c, float cx, float cy, float hw, float hh, String label, boolean active) {
        tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh);
        c.drawRoundRect(tmpRect, hh, hh, active ? fillActivePaint : fillPaint);
        c.drawRoundRect(tmpRect, hh, hh, editMode ? editPaint : (active ? ringActivePaint : ringPaint));
        c.drawText(label, cx, cy + smallTextPaint.getTextSize() * 0.35f, smallTextPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!isOverlayActive()) return false;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return false;
        float uiR = baseRadius(w, h);
        float r = uiR * padScale;

        int action = ev.getActionMasked();
        int idx = ev.getActionIndex();
        int id = ev.getPointerId(idx);
        float x = ev.getX(idx), y = ev.getY(idx);

        if (editMode) {
            return handleEditTouch(ev, action, idx, id, x, y, w, h, uiR, r);
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            int hit = hitAction(x, y, w, h, uiR, r);
            if (hit == ACT_NONE) return false;
            if (hit == ACT_EDIT) {
                releaseAllInputs();
                editMode = true;
                invalidate();
                return true;
            }
            if (hit == ACT_LSTICK && lStickPtr == -1) {
                lStickPtr = id;
                lOriginX = x;
                lOriginY = y;
                lDx = 0f;
                lDy = 0f;
                addPtr(id, ACT_LSTICK);
                invalidate();
                return true;
            }
            if (hit == ACT_RSTICK && rStickPtr == -1) {
                rStickPtr = id;
                rOriginX = x;
                rOriginY = y;
                rDx = 0f;
                rDy = 0f;
                addPtr(id, ACT_RSTICK);
                invalidate();
                return true;
            }
            if (hit == ACT_L2) {
                addPtr(id, ACT_L2);
                l2Pressed = true;
                Bg3Activity.nativeControllerAxis(4, 32767);
                invalidate();
                return true;
            }
            if (hit == ACT_R2) {
                addPtr(id, ACT_R2);
                r2Pressed = true;
                Bg3Activity.nativeControllerAxis(5, 32767);
                invalidate();
                return true;
            }
            if (hit >= 0 && hit <= 14) {
                addPtr(id, hit);
                pressedBtnMask |= (1 << hit);
                Bg3Activity.nativeControllerButton(hit, true);
                invalidate();
                return true;
            }
            return false;
        } else if (action == MotionEvent.ACTION_MOVE) {
            boolean handled = false;
            if (lStickPtr != -1) {
                int pi = ev.findPointerIndex(lStickPtr);
                if (pi >= 0) {
                    updateStick(true, ev.getX(pi) - lOriginX, ev.getY(pi) - lOriginY, r);
                    handled = true;
                }
            }
            if (rStickPtr != -1) {
                int pi = ev.findPointerIndex(rStickPtr);
                if (pi >= 0) {
                    updateStick(false, ev.getX(pi) - rOriginX, ev.getY(pi) - rOriginY, r * 0.90f);
                    handled = true;
                }
            }
            return handled || ptrCount > 0;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            int act = removePtr(id);
            if (act == ACT_NONE) return false;
            releaseAction(act);
            invalidate();
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            boolean had = ptrCount > 0;
            releaseAllInputs();
            return had;
        }
        return false;
    }

    private boolean handleEditTouch(MotionEvent ev, int action, int idx, int id,
                                    float x, float y, int w, int h, float uiR, float r) {
        computeEditPanelRects(w, h, uiR);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (rcDone.contains(x, y)) {
                editMode = false;
                dragPtr = -1;
                dragGrp = -1;
                saveLayout();
                invalidate();
                return true;
            }
            if (rcReset.contains(x, y)) {
                resetLayout();
                return true;
            }
            if (rcTouchMouse.contains(x, y)) {
                touchMouseEnabled = !touchMouseEnabled;
                saveLayout();
                invalidate();
                return true;
            }
            if (rcSize.contains(x, y)) {
                padScale = nextStep(padScale, SCALE_STEPS);
                saveLayout();
                invalidate();
                return true;
            }
            if (rcOpacity.contains(x, y)) {
                padOpacity = nextStep(padOpacity, OPACITY_STEPS);
                saveLayout();
                invalidate();
                return true;
            }
            if (rcZone.contains(x, y)) {
                stickZoneMul = nextStep(stickZoneMul, ZONE_STEPS);
                saveLayout();
                invalidate();
                return true;
            }
            if (dragPtr == -1) {
                int grp = hitGroupForDrag(x, y, w, h, r);
                if (grp >= 0) {
                    dragPtr = id;
                    dragGrp = grp;
                    return true;
                }
            }
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (dragPtr != -1 && dragGrp >= 0) {
                int pi = ev.findPointerIndex(dragPtr);
                if (pi >= 0) {
                    grpNx[dragGrp] = clamp(ev.getX(pi) / w, 0.04f, 0.96f);
                    grpNy[dragGrp] = clamp(ev.getY(pi) / h, 0.05f, 0.95f);
                    invalidate();
                }
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_CANCEL) {
            if (id == dragPtr || action == MotionEvent.ACTION_CANCEL) {
                dragPtr = -1;
                dragGrp = -1;
                saveLayout();
            }
            return true;
        }
        return true;
    }

    private void addPtr(int id, int act) {
        for (int i = 0; i < ptrCount; i++) {
            if (ptrIds[i] == id) { ptrActs[i] = act; return; }
        }
        if (ptrCount < MAX_PTRS) {
            ptrIds[ptrCount] = id;
            ptrActs[ptrCount] = act;
            ptrCount++;
        }
    }

    private int removePtr(int id) {
        for (int i = 0; i < ptrCount; i++) {
            if (ptrIds[i] == id) {
                int act = ptrActs[i];
                ptrCount--;
                ptrIds[i] = ptrIds[ptrCount];
                ptrActs[i] = ptrActs[ptrCount];
                return act;
            }
        }
        return ACT_NONE;
    }

    private void releaseAction(int act) {
        if (act == ACT_LSTICK) {
            lStickPtr = -1;
            lDx = 0f;
            lDy = 0f;
            Bg3Activity.nativeControllerAxis(0, 0);
            Bg3Activity.nativeControllerAxis(1, 0);
        } else if (act == ACT_RSTICK) {
            rStickPtr = -1;
            rDx = 0f;
            rDy = 0f;
            Bg3Activity.nativeControllerAxis(2, 0);
            Bg3Activity.nativeControllerAxis(3, 0);
        } else if (act == ACT_L2) {
            l2Pressed = false;
            Bg3Activity.nativeControllerAxis(4, 0);
        } else if (act == ACT_R2) {
            r2Pressed = false;
            Bg3Activity.nativeControllerAxis(5, 0);
        } else if (act >= 0 && act <= 14) {
            pressedBtnMask &= ~(1 << act);
            Bg3Activity.nativeControllerButton(act, false);
        }
    }

    private void releaseAllInputs() {
        for (int i = 0; i < ptrCount; i++) {
            releaseAction(ptrActs[i]);
        }
        ptrCount = 0;
        if (lStickPtr != -1) releaseAction(ACT_LSTICK);
        if (rStickPtr != -1) releaseAction(ACT_RSTICK);
        if (l2Pressed) releaseAction(ACT_L2);
        if (r2Pressed) releaseAction(ACT_R2);
        pressedBtnMask = 0;
        invalidate();
    }

    private void updateStick(boolean left, float dx, float dy, float r) {
        float dist = (float) Math.hypot(dx, dy);
        if (dist > r && dist > 0.001f) {
            dx = dx * r / dist;
            dy = dy * r / dist;
        }
        float nx = dx / r;
        float ny = dy / r;
        if (left) {
            lDx = nx;
            lDy = ny;
            Bg3Activity.nativeControllerAxis(0, Math.round(nx * 32767f));
            Bg3Activity.nativeControllerAxis(1, Math.round(ny * 32767f));
        } else {
            rDx = nx;
            rDy = ny;
            Bg3Activity.nativeControllerAxis(2, Math.round(nx * 32767f));
            Bg3Activity.nativeControllerAxis(3, Math.round(ny * 32767f));
        }
        invalidate();
    }

    private int hitAction(float x, float y, int w, int h, float uiR, float r) {
        /* Top-center Layout Edit pill (unscaled hitbox so it always stays easy to tap) */
        float eW = uiR * 0.62f, eH = uiR * 0.34f;
        if (Math.abs(x - w * 0.590f) <= eW && Math.abs(y - h * 0.075f) <= eH) return ACT_EDIT;
        float mpw = r * 0.62f, mph = r * 0.34f;
        if (Math.abs(x - gx(GRP_BACK, w)) <= mpw && Math.abs(y - gy(GRP_BACK, h)) <= mph) return 4;
        if (Math.abs(x - gx(GRP_START, w)) <= mpw && Math.abs(y - gy(GRP_START, h)) <= mph) return 6;

        /* Shoulders & Triggers (L2 / L1 / R1 / R2) */
        float pw = r * 0.70f, ph = r * 0.42f;
        if (Math.abs(x - gx(GRP_L2, w)) <= pw && Math.abs(y - gy(GRP_L2, h)) <= ph) return ACT_L2;
        if (Math.abs(x - gx(GRP_L1, w)) <= pw && Math.abs(y - gy(GRP_L1, h)) <= ph) return 9;
        if (Math.abs(x - gx(GRP_R1, w)) <= pw && Math.abs(y - gy(GRP_R1, h)) <= ph) return 10;
        if (Math.abs(x - gx(GRP_R2, w)) <= pw && Math.abs(y - gy(GRP_R2, h)) <= ph) return ACT_R2;

        /* L3 / R3 */
        float srHit = r * 0.40f;
        if (Math.hypot(x - gx(GRP_L3, w), y - gy(GRP_L3, h)) <= srHit) return 7;
        if (Math.hypot(x - gx(GRP_R3, w), y - gy(GRP_R3, h)) <= srHit) return 8;

        /* Face buttons (A=0, B=1, X=2, Y=3) */
        float br = r * 0.37f, bStep = br * 1.54f, bHit = br * 1.18f;
        float bx = gx(GRP_ABXY, w), by = gy(GRP_ABXY, h);
        if (Math.hypot(x - bx, y - (by + bStep)) <= bHit) return 0;
        if (Math.hypot(x - (bx + bStep), y - by) <= bHit) return 1;
        if (Math.hypot(x - (bx - bStep), y - by) <= bHit) return 2;
        if (Math.hypot(x - bx, y - (by - bStep)) <= bHit) return 3;

        /* D-Pad (Up=11, Down=12, Left=13, Right=14) */
        float dr = r * 0.31f, dStep = dr * 1.56f, dHit = dr * 1.18f;
        float dx = gx(GRP_DPAD, w), dy = gy(GRP_DPAD, h);
        if (Math.hypot(x - dx, y - (dy - dStep)) <= dHit) return 11;
        if (Math.hypot(x - dx, y - (dy + dStep)) <= dHit) return 12;
        if (Math.hypot(x - (dx - dStep), y - dy) <= dHit) return 13;
        if (Math.hypot(x - (dx + dStep), y - dy) <= dHit) return 14;

        /* Left & Right Joysticks (checked last so expanded floating stick zones never steal button taps) */
        if (Math.hypot(x - gx(GRP_LSTICK, w), y - gy(GRP_LSTICK, h)) <= r * 1.32f * stickZoneMul) return ACT_LSTICK;
        if (Math.hypot(x - gx(GRP_RSTICK, w), y - gy(GRP_RSTICK, h)) <= r * 1.22f * stickZoneMul) return ACT_RSTICK;

        return ACT_NONE;
    }

    private int hitGroupForDrag(float x, float y, int w, int h, float r) {
        int best = -1;
        float bestDist = r * 1.45f;
        for (int i = 0; i < GRP_COUNT; i++) {
            float d = (float) Math.hypot(x - gx(i, w), y - gy(i, h));
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }
}
