package com.locationlab.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

final class LabUi {
    static final int INK = 0xff17372d;
    static final int DARK = 0xff173b30;
    static final int GREEN = 0xff245d4b;
    static final int SAGE = 0xff547266;
    static final int PAPER = 0xfff7f7f0;
    static final int WHITE = 0xfffffefa;
    static final int LINE = 0xffdce5d9;
    static final int MINT = 0xffdfedce;
    static final int LIGHT = 0xffedf2e8;
    static final int WHITE_GREEN = 0xfff0f8e7;
    static final int SOFT_GREEN = 0xffbbd3c3;
    static final int ORANGE = 0xfff6d3aa;

    enum Icon { TARGET, SEARCH, LAYERS, PLUS, MINUS, PIN, ROUTE, STAR, PULSE, KEYBOARD, ARROW, BACK, CLOSE, PLAY, STOP, PAUSE, CHECK, MENU, MORE, FOLDER, COPY, DELETE }

    private final Context context;
    LabUi(Context context) { this.context = context; }

    int dp(float n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }

    GradientDrawable shape(int color, float radius, int border) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        if (border != 0) bg.setStroke(dp(1), border);
        return bg;
    }

    Drawable ripple(int background, float radius, int border) {
        int ripple = background == DARK || background == GREEN ? 0x22ffffff : 0x18173b30;
        return new RippleDrawable(ColorStateList.valueOf(ripple), shape(background, radius, border), shape(0xffffffff, radius, 0));
    }

    TextView text(String copy, int size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(copy);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(3), 1f);
        view.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return view;
    }

    TextView action(String label, Icon icon, int color, int background, float radius, Runnable task) {
        TextView view = text(label, 14, color, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setPadding(dp(10), dp(5), dp(10), dp(5));
        if (icon != null) {
            view.setCompoundDrawables(drawable(icon, color, 18), null, null, null);
            view.setCompoundDrawablePadding(dp(7));
        }
        view.setBackground(ripple(background, radius, 0));
        view.setFocusable(true);
        view.setAccessibilityDelegate(new android.view.View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(android.view.View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        view.setOnClickListener(target -> task.run());
        return view;
    }

    TextView icon(Icon icon, String description, int color, int background, float radius, Runnable task) {
        TextView view = action("", null, color, background, radius, task);
        view.setPadding(dp(13), 0, dp(13), 0);
        view.setMinWidth(dp(48));
        view.setContentDescription(description);
        Drawable mark = drawable(icon, color, 22);
        view.setCompoundDrawables(mark, null, null, null);
        return view;
    }

    LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(context);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    Drawable drawable(Icon icon, int color, int size) {
        Drawable drawable = new LabIcon(icon, color);
        drawable.setBounds(0, 0, dp(size), dp(size));
        return drawable;
    }

    private static final class LabIcon extends Drawable {
        private final Icon icon;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        LabIcon(Icon icon, int color) {
            this.icon = icon;
            paint.setColor(color);
            paint.setStrokeWidth(1.75f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
            path.reset();
            switch (icon) {
                case TARGET -> {
                    canvas.drawCircle(12, 12, 6.1f, paint);
                    lines(canvas, 12, 2, 12, 7);
                    lines(canvas, 12, 17, 12, 22);
                    lines(canvas, 2, 12, 7, 12);
                    lines(canvas, 17, 12, 22, 12);
                }
                case SEARCH -> {
                    canvas.drawCircle(10.5f, 10.5f, 5.7f, paint);
                    lines(canvas, 15, 15, 21, 21);
                }
                case LAYERS -> {
                    lines(canvas, 3, 9, 12, 4, 21, 9, 12, 14, 3, 9);
                    lines(canvas, 3, 14, 12, 19, 21, 14);
                }
                case PLUS -> { lines(canvas, 5, 12, 19, 12); lines(canvas, 12, 5, 12, 19); }
                case MINUS -> lines(canvas, 5, 12, 19, 12);
                case PIN -> {
                    path.moveTo(12, 22);
                    path.cubicTo(9, 18, 5, 15, 5, 10);
                    path.cubicTo(5, 1, 19, 1, 19, 10);
                    path.cubicTo(19, 15, 15, 18, 12, 22);
                    canvas.drawPath(path, paint);
                    canvas.drawCircle(12, 10, 2.2f, paint);
                }
                case ROUTE -> {
                    canvas.drawCircle(5, 6, 2.4f, paint);
                    canvas.drawCircle(19, 18, 2.4f, paint);
                    path.moveTo(7.5f, 6);
                    path.lineTo(16, 6);
                    path.cubicTo(21, 6, 21, 12, 16, 12);
                    path.lineTo(8, 12);
                    path.cubicTo(3, 12, 3, 18, 8, 18);
                    path.lineTo(16.5f, 18);
                    canvas.drawPath(path, paint);
                }
                case STAR -> lines(canvas, 12, 3, 15, 9, 21, 10, 16.5f, 14.5f, 17.5f, 21, 12, 18, 6.5f, 21, 7.5f, 14.5f, 3, 10, 9, 9, 12, 3);
                case PULSE -> lines(canvas, 2, 12, 6, 12, 9, 6, 13, 19, 16, 12, 22, 12);
                case KEYBOARD -> {
                    canvas.drawRoundRect(2.8f, 5, 21.2f, 19, 2, 2, paint);
                    for (int row = 0; row < 2; row++) for (int column = 0; column < 4; column++) {
                        canvas.drawPoint(7 + column * 3.3f, 9 + row * 3, paint);
                    }
                    lines(canvas, 8, 15.5f, 16, 15.5f);
                }
                case ARROW -> { lines(canvas, 4, 12, 20, 12); lines(canvas, 14, 6, 20, 12, 14, 18); }
                case BACK -> { lines(canvas, 5, 12, 20, 12); lines(canvas, 11, 6, 5, 12, 11, 18); }
                case CLOSE -> { lines(canvas, 6, 6, 18, 18); lines(canvas, 18, 6, 6, 18); }
                case PLAY -> lines(canvas, 8, 4, 20, 12, 8, 20, 8, 4);
                case STOP -> canvas.drawRoundRect(5, 5, 19, 19, 1, 1, paint);
                case PAUSE -> { lines(canvas, 9, 5, 9, 19); lines(canvas, 15, 5, 15, 19); }
                case CHECK -> lines(canvas, 4, 12, 9, 17, 20, 6);
                case MENU -> {
                    lines(canvas, 4, 6, 20, 6);
                    lines(canvas, 4, 12, 20, 12);
                    lines(canvas, 4, 18, 20, 18);
                }
                case MORE -> {
                    for (int i = 0; i < 3; i++) canvas.drawCircle(5 + 7 * i, 12, 0.7f, paint);
                }
                case FOLDER -> lines(canvas, 3, 20, 3, 5, 9, 5, 11, 8, 21, 8, 21, 20, 3, 20);
                case COPY -> {
                    canvas.drawRoundRect(8, 8, 20, 21, 2, 2, paint);
                    lines(canvas, 16, 4, 4, 4, 4, 16);
                }
                case DELETE -> {
                    lines(canvas, 4, 6, 20, 6);
                    lines(canvas, 9, 6, 9, 3, 15, 3, 15, 6);
                    lines(canvas, 6, 6, 7, 21, 17, 21, 18, 6);
                }
            }
            canvas.restore();
        }

        private void lines(Canvas canvas, float... coordinates) {
            path.reset();
            path.moveTo(coordinates[0], coordinates[1]);
            for (int i = 2; i < coordinates.length; i += 2) path.lineTo(coordinates[i], coordinates[i + 1]);
            canvas.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
