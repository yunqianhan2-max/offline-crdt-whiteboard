package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.EdgeToEdge;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import cn.edu.btbu.whiteboard.R;

final class BoardChrome {
    private final Context context;
    final boolean dark;
    final int base, card, text, muted, accent, tint, edge, error, errorTint, warning, success;

    BoardChrome(Context context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        base = ContextCompat.getColor(context, R.color.board_base);
        card = ContextCompat.getColor(context, R.color.board_card);
        text = ContextCompat.getColor(context, R.color.board_text);
        muted = ContextCompat.getColor(context, R.color.board_muted);
        accent = ContextCompat.getColor(context, R.color.board_accent);
        tint = ContextCompat.getColor(context, R.color.board_tint);
        edge = ContextCompat.getColor(context, R.color.board_edge);
        error = ContextCompat.getColor(context, R.color.board_error);
        errorTint = ContextCompat.getColor(context, R.color.board_error_tint);
        warning = ContextCompat.getColor(context, R.color.board_warning);
        success = ContextCompat.getColor(context, R.color.board_success);
    }

    static void insets(ComponentActivity host, View root, View top, View bottom) {
        EdgeToEdge.enable(host);
        int left = root.getPaddingLeft(), right = root.getPaddingRight();
        int rootTop = root.getPaddingTop(), rootBottom = root.getPaddingBottom();
        int topPadding = top.getPaddingTop(), bottomPadding = bottom.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            int lower = Math.max(safe.bottom, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom);
            root.setPadding(left + safe.left, rootTop + (top == root ? safe.top : 0),
                    right + safe.right, rootBottom + (bottom == root ? lower : 0));
            if (top != root) {
                top.setPadding(top.getPaddingLeft(), topPadding + safe.top, top.getPaddingRight(), top.getPaddingBottom());
            }
            if (bottom != root) {
                bottom.setPadding(bottom.getPaddingLeft(), bottom.getPaddingTop(), bottom.getPaddingRight(),
                        bottomPadding + lower);
            }
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    HorizontalScrollView scrollRow(LinearLayout row) {
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setFillViewport(true);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row, new FrameLayout.LayoutParams(-2, -2));
        return scroll;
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

    TextView avatar(String emoji, int color) {
        TextView view = label(emoji, 14, android.graphics.Color.WHITE, true);
        view.setGravity(Gravity.CENTER);
        GradientDrawable circle = rounded(color, 16);
        circle.setStroke(dp(1), card);
        view.setBackground(circle);
        return view;
    }

    TextView action(CharSequence title, Runnable callback) {
        TextView view = label(title, 13, accent, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setMinWidth(dp(48));
        view.setPadding(dp(12), 0, dp(12), 0);
        clickable(view, tint, 12, callback);
        return view;
    }

    void clickable(View view, int color, int radius, Runnable callback) {
        view.setBackground(ripple(rounded(color, radius), radius));
        view.setOnClickListener(ignored -> callback.run());
        view.setFocusable(true);
    }

    private RippleDrawable ripple(Drawable background, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.board_ripple)),
                background, rounded(-1, radius));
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
        item.setMinimumWidth(dp(48));
        item.setMinimumHeight(dp(48));
        item.setPadding(dp(2), dp(3), dp(2), dp(3));
        int[][] states = {{-android.R.attr.state_enabled}, {android.R.attr.state_selected}, {}};
        ColorStateList colors = new ColorStateList(states, new int[]{muted & 0x60ffffff, accent, muted});
        View icon = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            @Override protected void onDraw(Canvas canvas) {
                canvas.save();
                canvas.scale(getWidth() / 24f, getHeight() / 24f);
                paint.setColor(colors.getColorForState(getDrawableState(), muted));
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

            @Override protected void drawableStateChanged() {
                super.drawableStateChanged();
                invalidate();
            }

            private void line(int... points) {
                path.moveTo(points[0], points[1]);
                for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
            }
        };
        icon.setDuplicateParentStateEnabled(true);
        item.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView title = label(label, 12, muted, false);
        title.setDuplicateParentStateEnabled(true);
        title.setTextColor(colors);
        title.setGravity(Gravity.CENTER);
        item.addView(title);
        item.setContentDescription(label);
        StateListDrawable background = new StateListDrawable();
        background.addState(states[0], rounded(android.graphics.Color.TRANSPARENT, 12));
        background.addState(states[1], rounded(tint, 12));
        background.addState(states[2], rounded(android.graphics.Color.TRANSPARENT, 12));
        item.setBackground(ripple(background, 12));
        item.setOnClickListener(view -> callback.run());
        item.setFocusable(true);
        return item;
    }
}
