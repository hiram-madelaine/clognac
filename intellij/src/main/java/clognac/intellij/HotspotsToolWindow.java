package clognac.intellij;

import clojure.java.api.Clojure;
import clojure.lang.Util;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import org.jetbrains.annotations.NotNull;

/**
 * The tool window of the hotspots, for {@code clognac.intellij.hotspots}.
 *
 * <p>In Java because def-extension overrides every method of the interface, those
 * that have a default included.
 */
public final class HotspotsToolWindow implements ToolWindowFactory, DumbAware {

    /** The id of the toolWindow in plugin.xml. */
    static final String ID = "Clognac";

    static {
        try {
            // with the class loader of the plugin, as gen-class does
            Util.loadWithClass("/clognac/intellij/hotspots", HotspotsToolWindow.class);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        Clojure.var("clognac.intellij.hotspots", "create!").invoke(project, toolWindow);
    }
}
