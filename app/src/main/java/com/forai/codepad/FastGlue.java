package com.forai.codepad;

import android.graphics.Rect;
import android.text.Editable;
import android.text.Selection;
import android.text.Spannable;
import android.text.SpanWatcher;
import android.text.TextWatcher;
import android.view.ActionMode;
import android.view.GestureDetector;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Small Java adapters for the Android callback interfaces used by FastEditor. They are in Java so the
 * overrides never depend on the nullability annotations of a particular SDK version.
 */
public final class FastGlue {
    private FastGlue() {}

    /** Receives what the keyboard does to the small text window it is shown. */
    public interface MirrorListener {
        void onReplaced(int start, int before, int count, String added);
        void onSelection(int start, int end);
    }

    public static final class Mirror implements TextWatcher, SpanWatcher {
        private final MirrorListener l;

        public Mirror(MirrorListener l) {
            this.l = l;
        }

        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
            l.onReplaced(start, before, count, s.subSequence(start, start + count).toString());
        }

        @Override public void afterTextChanged(Editable s) {}

        @Override public void onSpanAdded(Spannable text, Object what, int start, int end) {
            sel(text, what);
        }

        @Override public void onSpanRemoved(Spannable text, Object what, int start, int end) {}

        @Override public void onSpanChanged(Spannable text, Object what, int ostart, int oend, int nstart, int nend) {
            sel(text, what);
        }

        private void sel(Spannable text, Object what) {
            if (what == Selection.SELECTION_START || what == Selection.SELECTION_END) {
                l.onSelection(Selection.getSelectionStart(text), Selection.getSelectionEnd(text));
            }
        }
    }

    public interface GestureTarget {
        boolean onDown(MotionEvent e);
        void onTap(MotionEvent e);
        void onLongPress(MotionEvent e);
        void onDrag(float dx, float dy);
        void onFling(float vx, float vy);
        void onDoubleTap(MotionEvent e);
    }

    public static final class Gestures extends GestureDetector.SimpleOnGestureListener {
        private final GestureTarget t;

        public Gestures(GestureTarget t) {
            this.t = t;
        }

        @Override public boolean onDown(MotionEvent e) {
            return t.onDown(e);
        }

        @Override public boolean onSingleTapUp(MotionEvent e) {
            t.onTap(e);
            return true;
        }

        @Override public void onLongPress(MotionEvent e) {
            t.onLongPress(e);
        }

        @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            t.onDrag(dx, dy);
            return true;
        }

        @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            t.onFling(vx, vy);
            return true;
        }

        @Override public boolean onDoubleTap(MotionEvent e) {
            t.onDoubleTap(e);
            return true;
        }
    }

    public interface ScaleTarget {
        void onScaleBegin();
        void onScale(float factor);
    }

    public static final class Scale extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        private final ScaleTarget t;

        public Scale(ScaleTarget t) {
            this.t = t;
        }

        @Override public boolean onScaleBegin(ScaleGestureDetector d) {
            t.onScaleBegin();
            return true;
        }

        @Override public boolean onScale(ScaleGestureDetector d) {
            t.onScale(d.getScaleFactor());
            return true;
        }
    }

    public interface MenuActions {
        boolean onAction(int id);
        Rect contentRect();
        boolean hasSelection();
        void onMenuClosed();
    }

    /** Floating Cut / Copy / Paste / Select all menu. */
    public static final class SelectionMenu extends ActionMode.Callback2 {
        public static final int CUT = 1, COPY = 2, PASTE = 3, SELECT_ALL = 4;
        private final MenuActions a;

        public SelectionMenu(MenuActions a) {
            this.a = a;
        }

        @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            if (a.hasSelection()) {
                menu.add(0, CUT, 0, "Cut");
                menu.add(0, COPY, 1, "Copy");
            }
            menu.add(0, PASTE, 2, "Paste");
            menu.add(0, SELECT_ALL, 3, "Select all");
            return true;
        }

        @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            return false;
        }

        @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            boolean r = a.onAction(item.getItemId());
            mode.finish();
            return r;
        }

        @Override public void onDestroyActionMode(ActionMode mode) {
            a.onMenuClosed();
        }

        @Override public void onGetContentRect(ActionMode mode, View view, Rect outRect) {
            outRect.set(a.contentRect());
        }
    }
}
