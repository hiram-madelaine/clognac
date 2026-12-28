(ns clognac.intellij.hotspots
  "The list of the unhealthy files of the project, opened by `HotspotsAction`."
  (:require [clognac.intellij.popup :as popup]
            [clognac.project :as project]
            [clognac.summary :as summary]
            [com.github.ericdallo.clj4intellij.app-manager :as app]
            [com.github.ericdallo.clj4intellij.tasks :as tasks])
  (:import [com.intellij.openapi.progress ProgressIndicator]
           [com.intellij.openapi.project Project]
           [com.intellij.openapi.ui.popup JBPopup JBPopupFactory]
           [com.intellij.openapi.vfs LocalFileSystem]))

(set! *warn-on-reflection* true)

(defn- places
  "Where the hotspots are: each one at its first unhealthy function."
  [root]
  (for [{:keys [file unhealthy] :as hotspot} (project/hotspots (project/analyze root))
        :let [virtual-file (.refreshAndFindFileByPath (LocalFileSystem/getInstance) (str root "/" file))]
        :when virtual-file]
    {:text (summary/hotspot hotspot), :file virtual-file, :line (:line (first unhealthy))}))

(defn- message ^JBPopup [^String text]
  (.createMessage (JBPopupFactory/getInstance) text))

(defn- analyze
  "What opens the popup to show, from the UI thread."
  [^Project project root]
  (try
    (if-let [places (seq (doall (places root)))]
      #(popup/places project "Clognac: Hotspots" places)
      #(message "Clognac: no unhealthy function in the project"))
    (catch Exception e
      #(message (str "Clognac: the project is not analyzed: " (ex-message e))))))

(defn show!
  "Analyzes the project in the background, each time: the commits and the tests
  are those of now."
  [^Project project]
  (when-let [root (.getBasePath project)]
    (tasks/run-background-task!
     project "Clognac: looking for hotspots"
     (fn [^ProgressIndicator indicator]
       (let [open (analyze project root)]
         (app/invoke-later!
          {:invoke-fn #(when-not (or (.isCanceled indicator) (.isDisposed project))
                         (.showCenteredInCurrentWindow ^JBPopup (open) project))}))))))
