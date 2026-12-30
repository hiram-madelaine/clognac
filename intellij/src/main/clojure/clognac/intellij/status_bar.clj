(ns clognac.intellij.status-bar
  "The health of the file being read, in the status bar and in the gutter."
  (:require [clognac.intellij.gutter :as gutter]
            [clognac.intellij.popup :as popup]
            [clognac.intellij.settings :as settings]
            [clognac.project :as project]
            [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.string :as str]
            [com.github.ericdallo.clj4intellij.app-manager :as app]
            [com.github.ericdallo.clj4intellij.extension :refer [def-extension]])
  (:import [com.intellij.openapi Disposable]
           [com.intellij.openapi.application ApplicationManager]
           [com.intellij.openapi.diagnostic Logger]
           [com.intellij.openapi.editor Document EditorFactory]
           [com.intellij.openapi.editor.event DocumentListener]
           [com.intellij.openapi.fileEditor FileDocumentManager FileEditorManager FileEditorManagerListener]
           [com.intellij.openapi.project Project]
           [com.intellij.openapi.util Disposer]
           [com.intellij.openapi.util.text StringUtil]
           [com.intellij.openapi.vfs VirtualFile]
           [com.intellij.openapi.wm StatusBar StatusBarWidget StatusBarWidget$MultipleTextValuesPresentation
            StatusBarWidgetFactory]
           [com.intellij.util Alarm Alarm$ThreadToUse]))

(set! *warn-on-reflection* true)

;; must be the id of the statusBarWidgetFactory in plugin.xml
(def ^:private ID "Clognac")

(def ^:private TYPING-DELAY "In milliseconds." 1000)

(def ^:private ^Logger logger (Logger/getInstance "clognac"))

(defn- clojure-file? [^VirtualFile file]
  (contains? #{"clj" "cljs" "cljc"} (.getExtension file)))

(defn- analyze
  "The analysis of the text of a file, compared to the base of the branch when
  there is one."
  [project ^VirtualFile file text]
  (try
    (binding [source/*thresholds* (settings/thresholds project)]
      (let [analysis (source/analyze text)
            base     (when (.isInLocalFileSystem file)
                       (project/base-analysis (.getPath file)))]
        (cond-> analysis base (source/compare-with base))))
    (catch Exception e
      {:error (ex-message e)})))

(defn- keep-analysis
  "The state with the `analysis` of `file`, unless another file is selected.

  Code is often unreadable while it is typed: the last analysis that is not an
  error stays."
  [state file analysis]
  (if (and (= file (:file state))
           (or (not (:error analysis)) (nil? (:unhealthy (:analysis state)))))
    (assoc state :analysis analysis)
    state))

(defn- show!
  "Updates the widget and the gutter, which keeps its icons while the code is
  unreadable. To be called from the UI thread."
  [^Project project document analysis ^StatusBar status-bar]
  (when-not (.isDisposed project)
    (.updateWidget status-bar ID)
    (when-not (:error analysis)
      (gutter/mark! project document (:unhealthy analysis)))))

(defn- refresh!
  "Analyzes what the editor holds, saved or not, then shows it. To be called away
  from the UI thread.

  An analysis is dropped when the text has changed meanwhile: another one is on
  its way."
  [project state ^VirtualFile file status-bar]
  (let [[^Document document text stamp]
        @(app/read-action!
          {:run-fn #(when-let [document (.getDocument (FileDocumentManager/getInstance) file)]
                      [document (.getText document) (.getModificationStamp document)])})]
    (when document
      (let [analysis (analyze project file text)]
        (when (= stamp (.getModificationStamp document))
          (.debug logger (str (.getName file) " - " (summary/status analysis)))
          (swap! state keep-analysis file analysis)
          (app/invoke-later! {:invoke-fn #(show! project document analysis status-bar)}))))))

(defn- schedule!
  "Refreshes in `delay` milliseconds, instead of what was scheduled before."
  [project ^Alarm alarm state status-bar delay]
  (.cancelAllRequests alarm)
  (let [file (:file @state)]
    (when (and file (clojure-file? file))
      (.addRequest alarm ^Runnable #(refresh! project state file status-bar) (int delay)))))

(defn- select!
  "Follows the selected file. `state` holds this `:file` and its `:analysis`,
  next to the `:files` of the project."
  [^Project project alarm state ^StatusBar status-bar]
  (app/invoke-later!
   {:invoke-fn
    (fn []
      (when-not (.isDisposed project)
        (let [file (first (.getSelectedFiles (FileEditorManager/getInstance project)))]
          (swap! state #(if (= file (:file %)) % (-> % (dissoc :analysis) (assoc :file file))))
          (.updateWidget status-bar ID)
          (schedule! project alarm state status-bar 0))))}))

(defn- load-project!
  "Analyzes the project, then keeps in `state` its `:files`, `{path analysis}`.
  To be called away from the UI thread."
  [^Project project state ^StatusBar status-bar]
  ;; ponytail: once per opening, so later commits and tests are not seen; listen
  ;; to the changes of the Git repository if that matters
  (when-let [root (.getBasePath project)]
    (try
      (let [files (into {} (map (juxt #(str root "/" (:file %)) identity)) (project/analyze root))]
        (swap! state assoc :files files)
        (app/invoke-later! {:invoke-fn #(.updateWidget status-bar ID)}))
      (catch Exception e
        (.info logger (str "The project is not analyzed: " (ex-message e)))))))

(defn- known
  "What the project knows of the file, nil as long as it is not analyzed, or for a
  file that is not one of its sources."
  [{:keys [^VirtualFile file files]}]
  (when file
    (get files (.getPath file))))

(defn- tooltip
  "The unhealthy functions of the file, then what the project knows of it."
  [{:keys [analysis] :as state}]
  (when-let [lines (seq (concat (summary/details analysis)
                                (when-let [known (known state)]
                                  (remove nil? [(summary/context known) (summary/changes-with known)]))))]
    (str "<html>" (str/join "<br>" (map #(StringUtil/escapeXmlEntities %) lines)) "</html>")))

(defn- places
  "The list of the unhealthy functions, then of the files that change with this
  one: choosing one goes to its line, or opens it.

  nil without any, and a click does nothing. The lines are those of the last
  analysis: what was typed in the last second shifts them."
  [project {:keys [file analysis] :as state}]
  (let [functions (map (fn [text {:keys [line]}] {:text text, :file file, :line line})
                       (summary/details analysis)
                       (:unhealthy analysis))
        partners  (for [[path :as partner] (summary/partners (known state))
                        :let [file (popup/project-file project path)]
                        :when file]
                    {:text (summary/partner partner), :file file})]
    (when-let [places (seq (concat functions partners))]
      (popup/places project places))))

(defn- widget [^Project project]
  (let [state (atom nil)]
    (reify
      StatusBarWidget
      (ID [_] ID)
      (getPresentation [this] this)
      (install [this status-bar]
        (let [alarm  (Alarm. Alarm$ThreadToUse/POOLED_THREAD ^Disposable this)
              select #(select! project alarm state status-bar)]
          (-> (.getMessageBus project)
              (.connect ^Disposable this)
              (.subscribe FileEditorManagerListener/FILE_EDITOR_MANAGER
                          (reify FileEditorManagerListener
                            (selectionChanged [_ _] (select)))))
          ;; typed, or changed on disk by another program: git, an agent...
          (.addDocumentListener
           (.getEventMulticaster (EditorFactory/getInstance))
           (reify DocumentListener
             (documentChanged [_ event]
               (when-let [file (.getFile (FileDocumentManager/getInstance) (.getDocument event))]
                 (when (= file (:file @state))
                   (schedule! project alarm state status-bar TYPING-DELAY)))))
           ^Disposable this)
          (settings/on-change! project this #(schedule! project alarm state status-bar 0))
          (select)
          (.executeOnPooledThread (ApplicationManager/getApplication)
                                  ^Runnable #(load-project! project state status-bar))))
      (dispose [_])

      StatusBarWidget$MultipleTextValuesPresentation
      (getSelectedValue [_] (summary/status (:analysis @state)))
      (getTooltipText [_] (tooltip @state))
      (getPopup [_] (places project @state)))))

;; def-extension overrides every method of the interface: one that is not
;; defined here throws, even when the interface has a default for it
#_{:clj-kondo/ignore [:unresolved-symbol]}
(def-extension StatusBarFactory []
  StatusBarWidgetFactory
  (getId [_] ID)
  (getDisplayName [_] "Clognac")
  (isAvailable [_ _] true)
  (canBeEnabledOn [_ _] true)
  (isConfigurable [_] true)
  (isEnabledByDefault [_] true)
  (createWidget
    ([_ project] (widget project))
    ([_ project _scope] (widget project)))
  (disposeWidget [_ widget] (Disposer/dispose ^Disposable widget)))
