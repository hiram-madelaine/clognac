package clognac.intellij;

import clojure.java.api.Clojure;
import clojure.lang.Util;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import org.jetbrains.annotations.NotNull;

/**
 * The entry of the Tools menu, for {@code clognac.intellij.hotspots}.
 *
 * <p>In Java because gen-class overrides every method that is not final in the
 * IDE we compile against: the later ones, where AnAction has more final methods,
 * refuse to load such a class.
 */
public final class HotspotsAction extends DumbAwareAction {

    static {
        try {
            // with the class loader of the plugin, as gen-class does
            Util.loadWithClass("/clognac/intellij/hotspots", HotspotsAction.class);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        event.getPresentation().setEnabled(event.getProject() != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Clojure.var("clognac.intellij.hotspots", "show!").invoke(event.getProject());
    }
}
