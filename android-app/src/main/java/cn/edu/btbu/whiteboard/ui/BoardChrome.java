package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

final class BoardChrome {
    private final Context context;
    final boolean dark;
    final int base, card, text, muted, accent, tint, edge;

    BoardChrome(Context context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        base = dark ? 0xff211f2e : 0xfff7f7fb;
        card = dark ? 0xff302c42 : 0xffffffff;
        text = dark ? 0xfff2edf9 : 0xff302b40;
        muted = dark ? 0xffb8afcd : 0xff625a74;
        accent = dark ? 0xffc8b7ff : 0xff6652b9;
        tint = dark ? 0xff43385e : 0xffede7f9;
        edge = dark ? 0xff49415d : 0xffe5dfef;
    }

    int dp(float value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    void surface(View view, int color, int radius, int elevation) {
        view.setBackground(rounded(color, radius));
        view.setElevation(dp(elevation));
    }

    TextView label(CharSequence title, int size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(title);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    TextView action(CharSequence title, Runnable callback) {
        TextView view = label(title, 13, accent, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setPadding(dp(12), 0, dp(12), 0);
        clickable(view, tint, 12, callback);
        return view;
    }

    void clickable(View view, int color, int radius, Runnable callback) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x266656b0),
                rounded(color, radius), rounded(-1, radius)));
        view.setOnClickListener(ignored -> callback.run());
        view.setFocusable(true);
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(context);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    View tool(String glyph, String label, Runnable callback) {
        LinearLayout item = column();
        item.setGravity(Gravity.CENTER);
        View icon = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            @Override protected void onDraw(Canvas canvas) {
                canvas.save();
                canvas.scale(getWidth() / 24f, getHeight() / 24f);
                paint.setColor(accent);
                paint.setStrokeWidth(1.65f);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                path.rewind();
                switch (glyph) {
                    case "select":
                        line(5, 3, 5, 20, 10, 15, 15, 21, 18, 19, 13, 13, 20, 13, 5, 3);
                        break;
                    case "pen":
                        line(4, 20, 6, 14, 16, 4, 20, 8, 10, 18, 4, 20);
                        line(13, 7, 17, 11);
                        break;
                    case "note":
                        line(4, 4, 20, 4, 20, 14, 14, 20, 4, 20, 4, 4);
                        line(14, 20, 14, 14, 20, 14);
                        line(8, 9, 16, 9);
                        break;
                    case "shape":
                        canvas.drawRoundRect(3, 9, 14, 20, 2, 2, paint);
                        canvas.drawCircle(16, 8, 5, paint);
                        break;
                    case "eraser":
                        line(4, 14, 13, 4, 20, 11, 12, 20, 9, 20, 4, 15, 4, 14);
                        line(8, 10, 16, 18);
                        break;
                    case "invite":
                        canvas.drawCircle(9, 7, 3.5f, paint);
                        line(2, 20, 2, 17, 5, 14, 13, 14, 15, 17, 15, 20, 2, 20);
                        line(19, 5, 19, 13);
                        line(15, 9, 23, 9);
                        break;
                    case "text": line(4, 7, 4, 4, 20, 4, 20, 7); line(12, 4, 12, 20); break;
                    case "undo": line(3, 11, 8, 6); line(3, 11, 8, 16); line(3, 11, 16, 11, 20, 15, 20, 19); break;
                    case "redo": line(21, 11, 16, 6); line(21, 11, 16, 16); line(21, 11, 8, 11, 4, 15, 4, 19); break;
                    case "back": line(15, 5, 8, 12, 15, 19); break;
                    default:
                        paint.setStyle(Paint.Style.FILL);
                        for (int x = 5; x <= 19; x += 7) canvas.drawCircle(x, 12, 1.4f, paint);
                }
                canvas.drawPath(path, paint);
                canvas.restore();
            }

            private void line(int... points) {
                path.moveTo(points[0], points[1]);
                for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
            }
        };
        item.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView title = label(label, 10, muted, false);
        title.setGravity(Gravity.CENTER);
        item.addView(title);
        item.setContentDescription(label);
        clickable(item, card, 12, callback);
        return item;
    }
}
