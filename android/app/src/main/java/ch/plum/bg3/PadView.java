package ch.plum.bg3;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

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

    private final float[] grpNx = new float[GRP_COUNT];
    private final float[] grpNy = new float[GRP_COUNT];

    private int padMode = MODE_AUTO;
    private boolean hiddenByHardware = false;
    private boolean editMode = false;
    private int dragPtr = -1;
    private int dragGrp = -1;

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bannerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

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

        loadLayout();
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
    }

    private void saveLayout() {
        SharedPreferences.Editor ed = getContext().getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE).edit();
        for (int i = 0; i < GRP_COUNT; i++) {
            ed.putFloat("pad_pos_" + GRP_KEYS[i] + "_x", grpNx[i]);
            ed.putFloat("pad_pos_" + GRP_KEYS[i] + "_y", grpNy[i]);
        }
        ed.apply();
    }

    private void resetLayout() {
        System.arraycopy(DEF_NX, 0, grpNx, 0, GRP_COUNT);
        System.arraycopy(DEF_NY, 0, grpNy, 0, GRP_COUNT);
        saveLayout();
        invalidate();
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
        float r = baseRadius(w, h);
        textPaint.setTextSize(Math.max(20f, r * 0.28f));
        smallTextPaint.setTextSize(Math.max(16f, r * 0.20f));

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

        float editCx = w * 0.590f, editCy = h * 0.075f;
        drawPillBtn(c, editCx, editCy, mpw, mph, editMode ? strDone : strEdit, editMode);
        if (editMode) {
            float resetCx = w * 0.680f;
            drawPillBtn(c, resetCx, editCy, mpw, mph, strReset, false);
            /* Hint banner */
            float bw = Math.min(w * 0.65f, r * 5.2f);
            float bh = r * 0.42f;
            tmpRect.set(w * 0.5f - bw * 0.5f, h * 0.145f, w * 0.5f + bw * 0.5f, h * 0.145f + bh);
            c.drawRoundRect(tmpRect, bh * 0.4f, bh * 0.4f, bannerPaint);
            c.drawRoundRect(tmpRect, bh * 0.4f, bh * 0.4f, editPaint);
            c.drawText(strEditHint, w * 0.5f, tmpRect.centerY() + smallTextPaint.getTextSize() * 0.35f, smallTextPaint);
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
        float r = baseRadius(w, h);

        int action = ev.getActionMasked();
        int idx = ev.getActionIndex();
        int id = ev.getPointerId(idx);
        float x = ev.getX(idx), y = ev.getY(idx);

        if (editMode) {
            return handleEditTouch(ev, action, idx, id, x, y, w, h, r);
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            int hit = hitAction(x, y, w, h, r);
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
                                    float x, float y, int w, int h, float r) {
        float mpw = r * 0.64f, mph = r * 0.34f;
        float editCx = w * 0.590f, editCy = h * 0.075f;
        float resetCx = w * 0.680f;
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (Math.abs(x - editCx) <= mpw && Math.abs(y - editCy) <= mph) {
                editMode = false;
                dragPtr = -1;
                dragGrp = -1;
                saveLayout();
                invalidate();
                return true;
            }
            if (Math.abs(x - resetCx) <= mpw && Math.abs(y - editCy) <= mph) {
                resetLayout();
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

    private int hitAction(float x, float y, int w, int h, float r) {
        /* Top-center Layout Edit pill */
        float mpw = r * 0.62f, mph = r * 0.34f;
        if (Math.abs(x - w * 0.590f) <= mpw && Math.abs(y - h * 0.075f) <= mph) return ACT_EDIT;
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

        /* Left & Right Joysticks */
        if (Math.hypot(x - gx(GRP_LSTICK, w), y - gy(GRP_LSTICK, h)) <= r * 1.32f) return ACT_LSTICK;
        if (Math.hypot(x - gx(GRP_RSTICK, w), y - gy(GRP_RSTICK, h)) <= r * 1.22f) return ACT_RSTICK;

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
