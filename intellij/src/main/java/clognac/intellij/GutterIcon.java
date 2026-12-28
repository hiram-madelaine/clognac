package clognac.intellij;

import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.util.IconLoader;
import javax.swing.Icon;
import org.jetbrains.annotations.NotNull;

/**
 * The mark of an unhealthy function in the gutter, for {@code clognac.intellij.gutter}.
 *
 * <p>In Java for the same reason as {@link HotspotsAction}: proxy too overrides
 * every method that is not final in the IDE we compile against.
 */
public final class GutterIcon extends GutterIconRenderer implements DumbAware {

    private static final Icon ICON = IconLoader.getIcon("/icons/unhealthy.svg", GutterIcon.class);

    private final String tooltip;

    public GutterIcon(@NotNull String tooltip) {
        this.tooltip = tooltip;
    }

    @Override
    public @NotNull Icon getIcon() {
        return ICON;
    }

    @Override
    public @NotNull String getTooltipText() {
        return tooltip;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GutterIcon icon && tooltip.equals(icon.tooltip);
    }

    @Override
    public int hashCode() {
        return tooltip.hashCode();
    }
}
