package serverhaven.ui;

import javax.swing.AbstractAction;
import javax.swing.JList;
import javax.swing.KeyStroke;
import javax.swing.ListModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.AWTEvent;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * A list whose rows can be dragged into another order. While a row is being dragged a line shows where it will go, and
 * letting go hands the new order to {@code onReorder}; the list doesn't move anything itself. Letting go beside the
 * list, or pressing Escape, leaves the order as it was.
 */
final class ReorderList<E> extends JList<E> {
    private static final long serialVersionUID = 1L;

    private final transient Consumer<List<E>> onReorder;
    /** What the button went down on. Kept by value, as the list can be refilled while it is being dragged. */
    private transient E grabbed;
    private Point grabbedAt;
    private boolean dragging;
    private int pointerX;
    /** How far down the visible part of the list the pointer is, which stays true while the list scrolls under it. */
    private int pointerInView;
    private final Timer autoScroll = new Timer(40, e -> scrollTowardsPointer());

    ReorderList(ListModel<E> model, Consumer<List<E>> onReorder) {
        super(model);
        this.onReorder = onReorder;
        enableEvents(AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK);
        getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancelDrag");
        getActionMap().put("cancelDrag", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                endDrag();
            }
        });
    }

    @Override
    protected void processMouseEvent(MouseEvent e) {
        // The list does its own selecting first.
        super.processMouseEvent(e);
        if (!SwingUtilities.isLeftMouseButton(e)) {
            return;
        }
        if (e.getID() == MouseEvent.MOUSE_PRESSED) {
            int row = locationToIndex(e.getPoint());
            boolean onRow = row >= 0 && getCellBounds(row, row).contains(e.getPoint());
            grabbed = onRow ? getModel().getElementAt(row) : null;
            grabbedAt = e.getPoint();
        } else if (e.getID() == MouseEvent.MOUSE_RELEASED) {
            drop();
        }
    }

    @Override
    protected void processMouseMotionEvent(MouseEvent e) {
        if (e.getID() != MouseEvent.MOUSE_DRAGGED) {
            super.processMouseMotionEvent(e);
            return;
        }
        // Drags aren't passed on: the list would move the selection along with the pointer.
        if (grabbed == null || getModel().getSize() < 2) {
            return;
        }
        if (!dragging) {
            if (e.getPoint().distance(grabbedAt) < UiScale.scale(6)) {
                return;
            }
            dragging = true;
            setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
            autoScroll.start();
        }
        pointerX = e.getX();
        pointerInView = e.getY() - getVisibleRect().y;
        repaint();
    }

    /** The gap the dragged row would go into, from 0 (above the first row) to the number of rows; -1 for nowhere. */
    private int gap() {
        if (!dragging) {
            return -1;
        }
        Rectangle view = getVisibleRect();
        int slack = UiScale.scale(24);
        if (pointerX < view.x - slack || pointerX > view.x + view.width + slack) {
            return -1;
        }
        Point p = new Point(view.x, view.y + Math.max(0, Math.min(pointerInView, view.height - 1)));
        int row = locationToIndex(p);
        if (row < 0) {
            return -1;
        }
        Rectangle cell = getCellBounds(row, row);
        return p.y < cell.y + cell.height / 2 ? row : row + 1;
    }

    private void drop() {
        E moved = grabbed;
        int gap = gap();
        endDrag();
        if (moved == null || gap < 0) {
            return;
        }
        List<E> order = new ArrayList<>();
        for (int i = 0; i < getModel().getSize(); i++) {
            order.add(getModel().getElementAt(i));
        }
        int from = order.indexOf(moved);
        if (from < 0 || gap == from || gap == from + 1) {
            return;
        }
        order.remove(from);
        order.add(gap > from ? gap - 1 : gap, moved);
        onReorder.accept(order);
    }

    private void endDrag() {
        grabbed = null;
        if (dragging) {
            dragging = false;
            autoScroll.stop();
            setCursor(null);
            repaint();
        }
    }

    /** Scrolls a long list while the dragged row is held at, or past, its top or bottom. */
    private void scrollTowardsPointer() {
        Rectangle view = getVisibleRect();
        int edge = UiScale.scale(18);
        int step = UiScale.scale(10);
        if (pointerInView < edge) {
            scrollRectToVisible(new Rectangle(view.x, Math.max(0, view.y - step), 1, 1));
        } else if (pointerInView > view.height - edge) {
            scrollRectToVisible(new Rectangle(view.x, Math.min(getHeight() - 1, view.y + view.height + step - 1), 1, 1));
        } else {
            return;
        }
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        int gap = gap();
        if (gap < 0) {
            return;
        }
        int thickness = UiScale.scale(3);
        int y = 0;
        if (gap > 0) {
            Rectangle above = getCellBounds(gap - 1, gap - 1);
            y = above.y + above.height - thickness / 2;
        }
        y = Math.max(0, Math.min(y, getHeight() - thickness));
        g.setColor(Theme.ACCENT);
        g.fillRect(UiScale.scale(4), y, getWidth() - UiScale.scale(8), thickness);
    }
}
