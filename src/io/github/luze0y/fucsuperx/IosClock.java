package io.github.luze0y.fucsuperx;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/** Keep the native clock's time, color, accessibility text and visibility policy. */
final class IosClock {
    private WeakReference<TextView> target = new WeakReference<>(null);
    private float size, appliedSize, x, y, appliedX, appliedY;
    private Typeface face, appliedFace;
    private Status status;
    private boolean showStatus;

    void apply(View view, IosLayout options) {
        restore();
        if (!(view instanceof TextView clock) || options == null
                || (options.clockSize == 0 && options.clockWeight == 0
                && options.clockX == 0 && options.clockY == 0 && !options.clockStatus)) return;
        float density = clock.getResources().getDisplayMetrics().density;
        target = new WeakReference<>(clock);
        size = clock.getTextSize();
        face = clock.getTypeface();
        x = clock.getTranslationX();
        y = clock.getTranslationY();
        appliedSize = options.clockSize > 0 ? options.clockSize * density : size;
        appliedFace = options.clockWeight > 0 ? Typeface.create(face, options.clockWeight, false) : face;
        appliedX = x + density * options.clockX;
        appliedY = y + density * options.clockY;
        if (size != appliedSize) clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, appliedSize);
        if (face != appliedFace) clock.setTypeface(appliedFace);
        if (x != appliedX) clock.setTranslationX(appliedX);
        if (y != appliedY) clock.setTranslationY(appliedY);
        showStatus = options.clockStatus;
        refreshStatus();
    }

    void restore() {
        showStatus = false;
        refreshStatus();
        status = null;
        TextView clock = target.get();
        if (clock == null) return;
        target.clear();
        // Avoid undoing a subsequent change by SystemUI (e.g. a theme or density update).
        if (size != appliedSize && clock.getTextSize() == appliedSize)
            clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        if (face != appliedFace && clock.getTypeface() == appliedFace) clock.setTypeface(face);
        if (x != appliedX && clock.getTranslationX() == appliedX) clock.setTranslationX(x);
        if (y != appliedY && clock.getTranslationY() == appliedY) clock.setTranslationY(y);
    }

    private enum Mode { NONE, DND, MUTE, VIBRATE, ALARM }

    private static Mode current(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        int filter = nm == null ? 0 : nm.getCurrentInterruptionFilter();
        if (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
                || filter == NotificationManager.INTERRUPTION_FILTER_ALARMS
                || filter == NotificationManager.INTERRUPTION_FILTER_NONE) return Mode.DND;
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio != null) {
            int mode = audio.getRingerMode();
            if (mode == AudioManager.RINGER_MODE_SILENT) return Mode.MUTE;
            if (mode == AudioManager.RINGER_MODE_VIBRATE) return Mode.VIBRATE;
        }
        AlarmManager alarm = context.getSystemService(AlarmManager.class);
        return alarm != null && alarm.getNextAlarmClock() != null ? Mode.ALARM : Mode.NONE;
    }

    void refreshStatus() {
        TextView clock = target.get();
        if (clock == null || (!showStatus && status == null)) return;
        Drawable[] icons = clock.getCompoundDrawablesRelative();
        if (icons[2] != null && icons[2] != status) return;
        Mode mode = Mode.NONE;
        if (showStatus) {
            try {
                mode = current(clock.getContext());
            } catch (RuntimeException unavailable) {
                // A restricted audio or alarm service must not affect time or signal rendering.
            }
        }
        if (mode == Mode.NONE && status == null) return;
        if (status != null && mode == status.mode && icons[2] == status) return;
        status = mode == Mode.NONE ? null : new Status(clock, mode);
        clock.setCompoundDrawablesRelative(icons[0], icons[1], status, icons[3]);
    }

    private static final class Status extends Drawable {
        final Mode mode;
        final WeakReference<TextView> clock;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Status(TextView view, Mode mode) {
            this.mode = mode;
            clock = new WeakReference<>(view);
            int side = Math.max(1, Math.round(view.getTextSize() * .86f));
            setBounds(0, 0, Math.round(side * 1.2f), side);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.45f);
        }

        @Override public void draw(Canvas c) {
            TextView v = clock.get();
            if (v == null) return;
            int save = c.save();
            c.translate(getBounds().left, getBounds().top);
            float scale = getBounds().height() / 14f;
            c.scale(scale, scale);
            c.translate(2.8f, 0);
            p.setColor(v.getCurrentTextColor());
            switch (mode) {
                case DND -> {
                    c.drawCircle(7, 7, 5.6f, p);
                    c.drawLine(4.5f, 7, 9.5f, 7, p);
                }
                case MUTE -> {
                    c.drawArc(3, 2, 11, 10, 180, 180, false, p);
                    c.drawLine(3, 6, 2, 10, p);
                    c.drawLine(11, 6, 12, 10, p);
                    c.drawLine(2, 10, 12, 10, p);
                    c.drawLine(6, 12, 8, 12, p);
                    c.drawLine(1, 1, 13, 13, p);
                }
                case VIBRATE -> {
                    c.drawRoundRect(4, 2, 10, 12, 1, 1, p);
                    c.drawLine(1.4f, 5, 1.4f, 9, p);
                    c.drawLine(12.6f, 5, 12.6f, 9, p);
                }
                case ALARM -> {
                    c.drawCircle(7, 8, 4.8f, p);
                    c.drawLine(7, 5, 7, 8, p);
                    c.drawLine(7, 8, 9, 9, p);
                    c.drawLine(1, 3, 3, 1, p);
                    c.drawLine(11, 1, 13, 3, p);
                }
                default -> {}
            }
            c.restoreToCount(save);
        }

        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { p.setColorFilter(filter); }
    }
}
