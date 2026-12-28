package clognac.intellij;

import clojure.lang.IFn;
import com.intellij.ui.ColoredTreeCellRenderer;
import javax.swing.JTree;
import org.jetbrains.annotations.NotNull;

/**
 * Draws a row of the tree, for {@code clognac.intellij.hotspots}: {@code render}
 * receives this component and the node.
 *
 * <p>In Java for the same reason as {@link GutterIcon}.
 */
public final class HotspotRenderer extends ColoredTreeCellRenderer {

    private final transient IFn render;

    public HotspotRenderer(@NotNull IFn render) {
        this.render = render;
    }

    @Override
    public void customizeCellRenderer(@NotNull JTree tree, Object node, boolean selected, boolean expanded,
                                      boolean leaf, int row, boolean hasFocus) {
        render.invoke(this, node);
    }
}
