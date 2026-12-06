package app.dayline;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

/** A release at the end of the track completes a drag that started on the thumb. */
final class SnoozeSlider extends FrameLayout {
    static final String LABEL = "Отложить на 1 минуту";
    private final TextView thumb;
    private final int thumbSize;
    private final int touchSlop;
    private final int endTolerance;
    private final Runnable onSlide;
    private float downX;
    private float downY;
    private boolean tracking;
    private boolean dragging;

    SnoozeSlider(Context context, Runnable onSlide, Runnable onAccessibleClick) {
        super(context);
        this.onSlide = onSlide;
        thumbSize = Ui.dp(context, 56);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        endTolerance = Ui.dp(context, 10);
        setMinimumHeight(Ui.dp(context, 64));
        setBackground(Ui.bg(Ui.MINT, Ui.GREEN, 18, context));
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription(LABEL + ". Протяните ползунок до конца");
        setOnClickListener(v -> onAccessibleClick.run());
        setDefaultFocusHighlightEnabled(true);

        TextView label = Ui.text(context, LABEL, 15, Ui.GREEN, true);
        label.setGravity(Gravity.CENTER);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        label.setPadding(0, Ui.dp(context, 10), 0, Ui.dp(context, 10));
        LayoutParams labelParams = new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        labelParams.leftMargin = labelParams.rightMargin = thumbSize + Ui.dp(context, 6);
        addView(label, labelParams);

        thumb = Ui.text(context, "›", 30, Ui.WHITE, true);
        thumb.setGravity(Gravity.CENTER);
        thumb.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        thumb.setBackground(Ui.bg(Ui.GREEN, 0, 15, context));
        LayoutParams thumbParams = new LayoutParams(thumbSize, thumbSize,
                Gravity.START | Gravity.CENTER_VERTICAL);
        thumbParams.setMarginStart(Ui.dp(context, 4));
        addView(thumb, thumbParams);
    }

    @Override public CharSequence getAccessibilityClassName() {
        return Button.class.getName();
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (isEnabled()) {
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                    AccessibilityNodeInfo.ACTION_CLICK, LABEL));
        }
    }

    @Override public void onRtlPropertiesChanged(int layoutDirection) {
        super.onRtlPropertiesChanged(layoutDirection);
        if (thumb != null) thumb.setText(layoutDirection == LAYOUT_DIRECTION_RTL ? "‹" : "›");
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        float x = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - event.getX() : event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                resetGesture();
                tracking = x <= thumbSize + Ui.dp(getContext(), 4)
                        && y >= thumb.getTop() && y <= thumb.getBottom();
                downX = x;
                downY = y;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!tracking) return true;
                float distance = x - downX;
                if (!dragging && Math.abs(y - downY) > touchSlop
                        && Math.abs(y - downY) > distance) {
                    resetGesture();
                    return true;
                }
                if (!dragging && distance > touchSlop) {
                    dragging = true;
                    ViewParent parent = getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) {
                    float offset = Math.min(travel(), Math.max(0, distance));
                    thumb.setTranslationX(getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -offset : offset);
                }
                return true;
            case MotionEvent.ACTION_UP:
                boolean completed = dragging && travel() > touchSlop
                        && x - downX >= travel() - endTolerance
                        && y >= 0 && y <= getHeight();
                resetGesture();
                if (completed) onSlide.run();
                return true;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                resetGesture();
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        // Accessibility and keyboard activation open a confirmation. Touch is handled above.
        return super.performClick();
    }

    private float travel() {
        return Math.max(0, getWidth() - thumbSize - 2 * Ui.dp(getContext(), 4));
    }

    private void resetGesture() {
        tracking = false;
        if (dragging && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        dragging = false;
        thumb.setTranslationX(0);
    }
}
