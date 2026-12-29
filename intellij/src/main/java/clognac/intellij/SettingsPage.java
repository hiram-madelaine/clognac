package clognac.intellij;

import clojure.java.api.Clojure;
import clojure.lang.Util;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurableProvider;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/**
 * The page of the settings, for {@code clognac.intellij.settings}.
 *
 * <p>In Java because the IDE creates it, with the project: it needs a class with
 * such a constructor.
 */
public final class SettingsPage extends ConfigurableProvider {

    static {
        try {
            // with the class loader of the plugin, as gen-class does
            Util.loadWithClass("/clognac/intellij/settings", SettingsPage.class);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final Project project;

    public SettingsPage(@NotNull Project project) {
        this.project = project;
    }

    @Override
    public @NotNull Configurable createConfigurable() {
        return (Configurable) Clojure.var("clognac.intellij.settings", "page").invoke(project);
    }
}
