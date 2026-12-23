(ns clognac.intellij.status-bar
  "The health of the file being read, in the status bar."
  (:require [clognac.project :as project]
            [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.string :as str]
            [com.github.ericdallo.clj4intellij.app-manager :as app]
            [com.github.ericdallo.clj4intellij.extension :refer [def-extension]])
  (:import [com.intellij.openapi Disposable]
           [com.intellij.openapi.application ApplicationManager]
           [com.intellij.openapi.diagnostic Logger]
           [com.intellij.openapi.fileEditor FileDocumentManager FileDocumentManagerListener FileEditorManager
            FileEditorManagerListener OpenFileDescriptor]
           [com.intellij.openapi.project Project]
           [com.intellij.openapi.ui.popup JBPopupFactory]
           [com.intellij.openapi.ui.popup.util BaseListPopupStep]
           [com.intellij.openapi.util Disposer]
           [com.intellij.openapi.util.text StringUtil]
           [com.intellij.openapi.vfs VirtualFile]
           [com.intellij.openapi.wm StatusBar StatusBarWidget StatusBarWidget$MultipleTextValuesPresentation
            StatusBarWidgetFactory]
           [java.util List]))

(set! *warn-on-reflection* true)

;; must be the id of the statusBarWidgetFactory in plugin.xml
(def ^:private id "Clognac")

(def ^:private ^Logger logger (Logger/getInstance "clognac"))

(defn- clojure-file? [^VirtualFile file]
  (contains? #{"clj" "cljs" "cljc"} (.getExtension file)))

(defn- analyze
  "The analysis of what the editor holds, saved or not, compared to the base of
  the branch when there is one."
  [^VirtualFile file]
  (let [text @(app/read-action!
               {:run-fn #(some-> (.getDocument (FileDocumentManager/getInstance) file) .getText)})]
    (when text
      (try
        (let [analysis (source/analyze text)
              base     (when (.isInLocalFileSystem file)
                         (project/base-analysis (.getPath file)))]
          (cond-> analysis base (source/compare-with base)))
        (catch Exception e
          {:error (ex-message e)})))))

(defn- refresh!
  "Analyzes the selected file away from the UI thread, then updates the widget.

  `state` holds the selected `:file` and its `:analysis`: one that ends once
  another file is selected is dropped."
  [^Project project state ^StatusBar status-bar]
  (app/invoke-later!
   {:invoke-fn
    (fn []
      (when-not (.isDisposed project)
        (let [^VirtualFile file (first (.getSelectedFiles (FileEditorManager/getInstance project)))
              same-file?        #(= file (:file %))]
          (swap! state #(if (same-file? %) % {:file file}))
          (.updateWidget status-bar id)
          (when (and file (clojure-file? file))
            (.executeOnPooledThread
             (ApplicationManager/getApplication)
             ^Runnable
             (fn []
               (let [analysis (analyze file)]
                 (.debug logger (str (.getName file) " - " (summary/status analysis)))
                 (swap! state #(cond-> % (same-file? %) (assoc :analysis analysis)))
                 (app/invoke-later! {:invoke-fn #(.updateWidget status-bar id)}))))))))}))

(defn- tooltip [analysis]
  (when-let [lines (seq (summary/details analysis))]
    (str "<html>" (str/join "<br>" (map #(StringUtil/escapeXmlEntities %) lines)) "</html>")))

(defn- popup
  "The list of the unhealthy functions: choosing one goes to its line.

  nil without any, and a click does nothing. The lines are those of the last
  analysis: what is typed since then, until it is saved, shifts them."
  [^Project project {:keys [^VirtualFile file analysis]}]
  (when-let [functions (seq (:unhealthy analysis))]
    (let [lines     (vec (summary/details analysis))
          line->row (zipmap lines (map :line functions))]
      (.createListPopup
       (JBPopupFactory/getInstance)
       (proxy [BaseListPopupStep] [nil ^List lines]
         (onChosen [line _final?]
           ;; once the popup is closed; the editor counts from 0
           (.doFinalStep ^BaseListPopupStep this
                         #(.navigate (OpenFileDescriptor. project file (int (dec (line->row line))) (int 0)) true))))))))

(defn- widget [^Project project]
  (let [state (atom nil)]
    (reify
      StatusBarWidget
      (ID [_] id)
      (getPresentation [this] this)
      (install [this status-bar]
        (let [refresh #(refresh! project state status-bar)
              on-change (fn [document]
                          (when (= (:file @state) (.getFile (FileDocumentManager/getInstance) document))
                            (refresh)))]
          (-> (.getMessageBus project)
              (.connect ^Disposable this)
              (.subscribe FileEditorManagerListener/FILE_EDITOR_MANAGER
                          (reify FileEditorManagerListener
                            (selectionChanged [_ _] (refresh)))))
          (-> (.getMessageBus (ApplicationManager/getApplication))
              (.connect ^Disposable this)
              (.subscribe FileDocumentManagerListener/TOPIC
                          (reify FileDocumentManagerListener
                            (beforeDocumentSaving [_ document] (on-change document))
                            ;; changed on disk by another program: git, an agent...
                            (fileContentReloaded [_ _ document] (on-change document)))))
          (refresh)))
      (dispose [_])

      StatusBarWidget$MultipleTextValuesPresentation
      (getSelectedValue [_] (summary/status (:analysis @state)))
      (getTooltipText [_] (tooltip (:analysis @state)))
      (getPopup [_] (popup project @state)))))

;; def-extension overrides every method of the interface: one that is not
;; defined here throws, even when the interface has a default for it
#_{:clj-kondo/ignore [:unresolved-symbol]}
(def-extension StatusBarFactory []
  StatusBarWidgetFactory
  (getId [_] id)
  (getDisplayName [_] "Clognac")
  (isAvailable [_ _] true)
  (canBeEnabledOn [_ _] true)
  (isConfigurable [_] true)
  (isEnabledByDefault [_] true)
  (createWidget
    ([_ project] (widget project))
    ([_ project _scope] (widget project)))
  (disposeWidget [_ widget] (Disposer/dispose ^Disposable widget)))
