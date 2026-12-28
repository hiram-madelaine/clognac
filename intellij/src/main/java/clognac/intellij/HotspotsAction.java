package clognac.intellij;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import org.jetbrains.annotations.NotNull;

/**
 * The entry of the Tools menu, which opens {@link HotspotsToolWindow}.
 *
 * <p>In Java because gen-class overrides every method that is not final in the
 * IDE we compile against: the later ones, where AnAction has more final methods,
 * refuse to load such a class.
 */
public final class HotspotsAction extends DumbAwareAction {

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
        Project project = event.getProject();
        ToolWindow toolWindow =
            project == null ? null : ToolWindowManager.getInstance(project).getToolWindow(HotspotsToolWindow.ID);
        if (toolWindow != null) {
            toolWindow.activate(null);
        }
    }
}
