package ca.canadianiptv.app;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class ThemeDialogs {
    static final int BG = Color.rgb(10, 12, 16);
    static final int RAIL_BG = Color.rgb(15, 18, 24);
    static final int GROUP_BG = Color.rgb(19, 23, 30);
    static final int PANEL = Color.rgb(24, 29, 38);
    static final int PANEL_LIGHT = Color.rgb(35, 42, 53);
    static final int DIVIDER = Color.rgb(34, 41, 52);
    static final int RED = Color.rgb(220, 48, 58);
    static final int RED_DARK = Color.rgb(72, 22, 28);
    static final int WHITE = Color.rgb(245, 247, 250);
    static final int MUTED = Color.rgb(157, 167, 181);
    static final int GREEN = Color.rgb(56, 193, 114);

    private ThemeDialogs() {}

    static int dp(Context ctx, int value) {
        return (int) (value * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    static GradientDrawable round(Context ctx, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    static TextView text(Context ctx, String value, int sizeSp, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(value);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    static TextView pill(Context ctx, String label, int restColor, int strokeColor) {
        TextView view = text(ctx, label, 13, WHITE, true);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(ctx, 18), dp(ctx, 10), dp(ctx, 18), dp(ctx, 10));
        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setClickable(true);
        GradientDrawable restBg = round(ctx, restColor, 8);
        restBg.setStroke(dp(ctx, 1), strokeColor);
        view.setBackground(restBg);
        view.setOnFocusChangeListener((v, focused) -> {
            GradientDrawable bg = round(ctx, focused ? RED : restColor, 8);
            bg.setStroke(dp(ctx, focused ? 2 : 1), focused ? WHITE : strokeColor);
            view.setBackground(bg);
        });
        return view;
    }

    private static Dialog createBaseDialog(Context ctx, boolean cancelable) {
        Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(cancelable);
        dialog.setCanceledOnTouchOutside(cancelable);
        return dialog;
    }

    private static void applyWindowStyle(Context ctx, Dialog dialog, int targetWidthDp) {
        if (dialog.getWindow() != null) {
            int maxWidth = Math.min(dp(ctx, targetWidthDp), ctx.getResources().getDisplayMetrics().widthPixels - dp(ctx, 32));
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
            dialog.getWindow().setDimAmount(0.75f);
        }
    }

    private static LinearLayout createCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(ctx, 1), dp(ctx, 1), dp(ctx, 1), dp(ctx, 1));
        GradientDrawable cardBg = round(ctx, RAIL_BG, 14);
        cardBg.setStroke(dp(ctx, 1), DIVIDER);
        card.setBackground(cardBg);
        return card;
    }

    private static void addHeader(Context ctx, LinearLayout card, String iconText, String title, String subtitleTag) {
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 14));
        GradientDrawable headerBg = new GradientDrawable();
        headerBg.setColor(PANEL);
        float r = dp(ctx, 13);
        headerBg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        header.setBackground(headerBg);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView badge = text(ctx, iconText == null || iconText.isEmpty() ? "TV" : iconText, 13, RED, true);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable badgeBg = round(ctx, RED_DARK, 8);
        badgeBg.setStroke(dp(ctx, 1), RED);
        badge.setBackground(badgeBg);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(ctx, 32), dp(ctx, 32));
        bp.rightMargin = dp(ctx, 12);
        header.addView(badge, bp);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        header.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView titleView = text(ctx, title == null ? "" : title, 16, WHITE, true);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleView);

        SpannableString brand = new SpannableString(subtitleTag == null || subtitleTag.isEmpty() ? "CANADIAN IPTV" : subtitleTag);
        if (brand.toString().startsWith("CANADIAN IPTV")) {
            brand.setSpan(new ForegroundColorSpan(MUTED), 0, 9, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            brand.setSpan(new ForegroundColorSpan(RED), 9, 13, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else {
            brand.setSpan(new ForegroundColorSpan(RED), 0, brand.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        TextView brandView = text(ctx, "", 10, MUTED, true);
        brandView.setText(brand);
        brandView.setLetterSpacing(0.05f);
        LinearLayout.LayoutParams brp = new LinearLayout.LayoutParams(-1, -2);
        brp.topMargin = dp(ctx, 2);
        textCol.addView(brandView, brp);

        View div = new View(ctx);
        div.setBackgroundColor(DIVIDER);
        card.addView(div, new LinearLayout.LayoutParams(-1, 1));
    }

    static Dialog showLoading(Context ctx, String title, String message) {
        Dialog dialog = createBaseDialog(ctx, false);
        LinearLayout card = createCard(ctx);
        addHeader(ctx, card, "↻", title, "CANADIAN IPTV");

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setPadding(dp(ctx, 20), dp(ctx, 20), dp(ctx, 20), dp(ctx, 22));
        card.addView(body, new LinearLayout.LayoutParams(-1, -2));

        ProgressBar spinner = new ProgressBar(ctx);
        spinner.setIndeterminate(true);
        spinner.getIndeterminateDrawable().setColorFilter(RED, android.graphics.PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(ctx, 28), dp(ctx, 28));
        sp.rightMargin = dp(ctx, 14);
        body.addView(spinner, sp);

        TextView msg = text(ctx, message == null ? "Loading…" : message, 14, WHITE, false);
        body.addView(msg, new LinearLayout.LayoutParams(0, -2, 1f));

        dialog.setContentView(card);
        applyWindowStyle(ctx, dialog, 440);
        dialog.show();
        return dialog;
    }

    static Dialog showMessage(Context ctx, String icon, String title, String message,
            String positiveLabel, Runnable onPositive) {
        return showMessage(ctx, icon, title, message, positiveLabel, onPositive, null, null, null, null);
    }

    static Dialog showMessage(Context ctx, String icon, String title, String message,
            String positiveLabel, Runnable onPositive,
            String neutralLabel, Runnable onNeutral,
            String negativeLabel, Runnable onNegative) {
        return showMessageInternal(ctx, icon, title, message, positiveLabel, onPositive,
            neutralLabel, onNeutral, negativeLabel, onNegative, false);
    }

    static Dialog showMessagePrimaryFocus(Context ctx, String icon, String title, String message,
            String positiveLabel, Runnable onPositive,
            String neutralLabel, Runnable onNeutral,
            String negativeLabel, Runnable onNegative) {
        return showMessageInternal(ctx, icon, title, message, positiveLabel, onPositive,
            neutralLabel, onNeutral, negativeLabel, onNegative, true);
    }

    static Dialog showResumePrompt(Context ctx, String title, String message,
            String resumeLabel, Runnable onResume,
            String restartLabel, Runnable onRestart) {
        return showMessageInternal(ctx, "▶", title, message, resumeLabel, onResume,
            restartLabel, onRestart, "CANCEL", null, true);
    }

    private static Dialog showMessageInternal(Context ctx, String icon, String title, String message,
            String positiveLabel, Runnable onPositive,
            String neutralLabel, Runnable onNeutral,
            String negativeLabel, Runnable onNegative,
            boolean focusPositiveFirst) {
        Dialog dialog = createBaseDialog(ctx, true);
        LinearLayout card = createCard(ctx);
        addHeader(ctx, card, icon, title, "CANADIAN IPTV");

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 18));
        card.addView(body, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFocusable(false);
        int maxH = Math.min(dp(ctx, 420), (ctx.getResources().getDisplayMetrics().heightPixels * 68) / 100);
        LinearLayout.LayoutParams scrLp = new LinearLayout.LayoutParams(-1, -2);
        body.addView(scroll, scrLp);

        TextView msgView = text(ctx, message == null ? "" : message, 14, WHITE, false);
        msgView.setLineSpacing(dp(ctx, 3), 1.0f);
        scroll.addView(msgView, new LinearLayout.LayoutParams(-1, -2));
        scroll.post(() -> {
            if (msgView.getHeight() > maxH) {
                scrLp.height = maxH;
                scroll.setLayoutParams(scrLp);
            }
        });

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(ctx, 16);
        body.addView(actions, actLp);

        View firstFocus = null;
        TextView posBtn = null;
        if (negativeLabel != null) {
            TextView negBtn = pill(ctx, negativeLabel, PANEL_LIGHT, DIVIDER);
            negBtn.setMinWidth(dp(ctx, 96));
            negBtn.setOnClickListener(v -> {
                dialog.dismiss();
                if (onNegative != null) onNegative.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(ctx, 10);
            actions.addView(negBtn, lp);
            firstFocus = negBtn;
        }
        if (neutralLabel != null) {
            TextView neuBtn = pill(ctx, neutralLabel, PANEL_LIGHT, DIVIDER);
            neuBtn.setMinWidth(dp(ctx, 96));
            neuBtn.setOnClickListener(v -> {
                dialog.dismiss();
                if (onNeutral != null) onNeutral.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(ctx, 10);
            actions.addView(neuBtn, lp);
            if (firstFocus == null) firstFocus = neuBtn;
        }
        if (positiveLabel != null) {
            posBtn = pill(ctx, positiveLabel, RED_DARK, RED);
            posBtn.setMinWidth(dp(ctx, 96));
            posBtn.setOnClickListener(v -> {
                dialog.dismiss();
                if (onPositive != null) onPositive.run();
            });
            actions.addView(posBtn, new LinearLayout.LayoutParams(-2, -2));
            if (focusPositiveFirst || firstFocus == null) firstFocus = posBtn;
        }

        dialog.setContentView(card);
        applyWindowStyle(ctx, dialog, 520);
        final View focusTarget = firstFocus;
        dialog.setOnShowListener(d -> {
            if (focusTarget != null) focusTarget.requestFocus();
        });
        dialog.show();
        return dialog;
    }

    static Dialog showMenu(Context ctx, String icon, String title, String[] items, int checkedIndex,
            IntConsumer onSelect, String cancelLabel) {
        Dialog dialog = createBaseDialog(ctx, true);
        LinearLayout card = createCard(ctx);
        addHeader(ctx, card, icon, title, "CANADIAN IPTV");

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 14));
        card.addView(body, new LinearLayout.LayoutParams(-1, -2));

        ListView list = new ListView(ctx);
        list.setDivider(new ColorDrawable(DIVIDER));
        list.setDividerHeight(1);
        list.setItemsCanFocus(false);
        list.setSelector(new ColorDrawable(RED));
        list.setDrawSelectorOnTop(false);

        int maxListHeight = Math.min(dp(ctx, 320), ctx.getResources().getDisplayMetrics().heightPixels / 2);
        int estimatedHeight = items.length * dp(ctx, 48) + Math.max(0, items.length - 1);
        int listHeight = Math.min(maxListHeight, Math.max(dp(ctx, 48), estimatedHeight));
        body.addView(list, new LinearLayout.LayoutParams(-1, listHeight));

        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return items.length; }
            @Override public Object getItem(int position) { return items[position]; }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView row;
                if (convertView instanceof TextView) {
                    row = (TextView) convertView;
                } else {
                    row = text(ctx, "", 14, WHITE, false);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10));
                    row.setSingleLine(true);
                    row.setEllipsize(TextUtils.TruncateAt.END);
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(ctx, 46)));
                }
                boolean isChecked = position == checkedIndex;
                row.setText((isChecked ? "●  " : "") + items[position]);
                row.setTextColor(WHITE);
                row.setTypeface(Typeface.DEFAULT, isChecked ? Typeface.BOLD : Typeface.NORMAL);
                row.setBackgroundColor(isChecked ? RED_DARK : Color.TRANSPARENT);
                return row;
            }
        });

        list.setOnItemClickListener((AdapterView<?> parent, View view, int position, long id) -> {
            dialog.dismiss();
            if (onSelect != null) onSelect.accept(position);
        });

        if (cancelLabel != null) {
            LinearLayout footer = new LinearLayout(ctx);
            footer.setGravity(Gravity.END);
            footer.setPadding(dp(ctx, 6), dp(ctx, 10), dp(ctx, 6), dp(ctx, 2));
            body.addView(footer, new LinearLayout.LayoutParams(-1, -2));

            TextView cancelBtn = pill(ctx, cancelLabel, PANEL_LIGHT, DIVIDER);
            cancelBtn.setOnClickListener(v -> dialog.dismiss());
            footer.addView(cancelBtn, new LinearLayout.LayoutParams(-2, -2));
        }

        dialog.setContentView(card);
        applyWindowStyle(ctx, dialog, 460);
        dialog.setOnShowListener(d -> {
            if (checkedIndex >= 0 && checkedIndex < items.length) {
                list.setSelection(checkedIndex);
            }
            list.requestFocus();
        });
        dialog.show();
        return dialog;
    }

    static Dialog showCustom(Context ctx, String icon, String title, String subtitleTag, View contentView,
            String closeLabel, DialogInterface.OnDismissListener onDismiss, View initialFocus) {
        Dialog dialog = createBaseDialog(ctx, true);
        LinearLayout card = createCard(ctx);
        addHeader(ctx, card, icon, title, subtitleTag);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 18), dp(ctx, 14), dp(ctx, 18), dp(ctx, 16));
        card.addView(body, new LinearLayout.LayoutParams(-1, -2));

        body.addView(contentView, new LinearLayout.LayoutParams(-1, -2));

        if (closeLabel != null) {
            LinearLayout footer = new LinearLayout(ctx);
            footer.setGravity(Gravity.END);
            footer.setPadding(0, dp(ctx, 14), 0, 0);
            body.addView(footer, new LinearLayout.LayoutParams(-1, -2));

            TextView closeBtn = pill(ctx, closeLabel, PANEL_LIGHT, DIVIDER);
            closeBtn.setOnClickListener(v -> dialog.dismiss());
            footer.addView(closeBtn, new LinearLayout.LayoutParams(-2, -2));
            if (initialFocus == null) initialFocus = closeBtn;
        }

        if (onDismiss != null) dialog.setOnDismissListener(onDismiss);
        dialog.setContentView(card);
        applyWindowStyle(ctx, dialog, 540);
        final View focusTarget = initialFocus;
        dialog.setOnShowListener(d -> {
            if (focusTarget != null) focusTarget.requestFocus();
        });
        dialog.show();
        return dialog;
    }

    static Dialog showPinDialog(Context ctx, String title, String subtitle, boolean confirmTwice,
            Consumer<String> onPinEntered, Runnable onCancel) {
        Dialog dialog = createBaseDialog(ctx, true);
        LinearLayout card = createCard(ctx);
        addHeader(ctx, card, "🔒", title, "PARENTAL CONTROLS");

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(ctx, 20), dp(ctx, 16), dp(ctx, 20), dp(ctx, 18));
        card.addView(body, new LinearLayout.LayoutParams(-1, -2));

        TextView subView = text(ctx, subtitle == null ? "Enter 4-digit PIN" : subtitle, 13, MUTED, false);
        subView.setGravity(Gravity.CENTER);
        body.addView(subView, new LinearLayout.LayoutParams(-1, -2));

        TextView pinDisplay = text(ctx, "○   ○   ○   ○", 22, WHITE, true);
        pinDisplay.setGravity(Gravity.CENTER);
        pinDisplay.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        GradientDrawable pinBox = round(ctx, PANEL, 10);
        pinBox.setStroke(dp(ctx, 1), DIVIDER);
        pinDisplay.setBackground(pinBox);
        LinearLayout.LayoutParams pdLp = new LinearLayout.LayoutParams(-1, -2);
        pdLp.topMargin = dp(ctx, 12);
        body.addView(pinDisplay, pdLp);

        final StringBuilder entered = new StringBuilder();
        final String[] firstPin = {""};

        Runnable updateDots = () -> {
            StringBuilder dots = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                if (i > 0) dots.append("   ");
                dots.append(i < entered.length() ? "●" : "○");
            }
            pinDisplay.setText(dots.toString());
        };

        Consumer<String> appendDigit = digit -> {
            if (entered.length() >= 4) return;
            entered.append(digit);
            updateDots.run();
            if (entered.length() == 4) {
                String value = entered.toString();
                if (confirmTwice && firstPin[0].isEmpty()) {
                    firstPin[0] = value;
                    entered.setLength(0);
                    updateDots.run();
                    subView.setText("Re-enter the 4-digit PIN to confirm");
                    subView.setTextColor(WHITE);
                } else if (confirmTwice && !firstPin[0].equals(value)) {
                    firstPin[0] = "";
                    entered.setLength(0);
                    updateDots.run();
                    subView.setText("PINs did not match — try again");
                    subView.setTextColor(RED);
                } else {
                    dialog.dismiss();
                    if (onPinEntered != null) onPinEntered.accept(value);
                }
            }
        };

        String[][] grid = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"⌫", "0", "CANCEL"}
        };
        LinearLayout keypad = new LinearLayout(ctx);
        keypad.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams kpLp = new LinearLayout.LayoutParams(-2, -2);
        kpLp.topMargin = dp(ctx, 14);
        body.addView(keypad, kpLp);

        View firstKey = null;
        for (String[] rowKeys : grid) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-2, -2);
            rowLp.topMargin = dp(ctx, 8);
            keypad.addView(row, rowLp);
            for (int c = 0; c < rowKeys.length; c++) {
                String label = rowKeys[c];
                boolean isAction = "⌫".equals(label) || "CANCEL".equals(label);
                TextView btn = pill(ctx, label, isAction ? PANEL_LIGHT : PANEL, DIVIDER);
                btn.setTextSize("CANCEL".equals(label) ? 11 : 16);
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(ctx, 84), dp(ctx, 44));
                if (c > 0) bp.leftMargin = dp(ctx, 8);
                row.addView(btn, bp);
                if (firstKey == null) firstKey = btn;
                btn.setOnClickListener(v -> {
                    if ("CANCEL".equals(label)) {
                        dialog.dismiss();
                        if (onCancel != null) onCancel.run();
                    } else if ("⌫".equals(label)) {
                        if (entered.length() > 0) {
                            entered.deleteCharAt(entered.length() - 1);
                            updateDots.run();
                        }
                    } else {
                        appendDigit.accept(label);
                    }
                });
            }
        }

        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
                appendDigit.accept(String.valueOf(keyCode - KeyEvent.KEYCODE_0));
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DEL && entered.length() > 0) {
                entered.deleteCharAt(entered.length() - 1);
                updateDots.run();
                return true;
            }
            return false;
        });

        dialog.setOnCancelListener(d -> {
            if (onCancel != null) onCancel.run();
        });

        dialog.setContentView(card);
        applyWindowStyle(ctx, dialog, 360);
        final View focusTarget = firstKey;
        dialog.setOnShowListener(d -> {
            if (focusTarget != null) focusTarget.requestFocus();
        });
        dialog.show();
        return dialog;
    }
}
