(ns clognac.intellij.status-bar
  "The health of the file being read, in the status bar."
  (:require [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.string :as str]
            [com.github.ericdallo.clj4intellij.app-manager :as app]
            [com.github.ericdallo.clj4intellij.extension :refer [def-extension]])
  (:import [com.intellij.openapi Disposable]
           [com.intellij.openapi.application ApplicationManager]
           [com.intellij.openapi.diagnostic Logger]
           [com.intellij.openapi.fileEditor FileDocumentManager FileDocumentManagerListener FileEditorManager
            FileEditorManagerListener]
           [com.intellij.openapi.project Project]
           [com.intellij.openapi.util Disposer]
           [com.intellij.openapi.util.text StringUtil]
           [com.intellij.openapi.vfs VirtualFile]
           [com.intellij.openapi.wm StatusBar StatusBarWidget StatusBarWidget$TextPresentation StatusBarWidgetFactory]
           [java.awt Component]))

(set! *warn-on-reflection* true)

;; must be the id of the statusBarWidgetFactory in plugin.xml
(def ^:private id "Clognac")

(def ^:private ^Logger logger (Logger/getInstance "clognac"))

(defn- clojure-file? [^VirtualFile file]
  (contains? #{"clj" "cljs" "cljc"} (.getExtension file)))

(defn- analyze
  "The analysis of what the editor holds, saved or not."
  [^VirtualFile file]
  (let [text @(app/read-action!
               {:run-fn #(some-> (.getDocument (FileDocumentManager/getInstance) file) .getText)})]
    (when text
      (try
        (source/analyze text)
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

      StatusBarWidget$TextPresentation
      (getText [_] (summary/status (:analysis @state)))
      (getTooltipText [_] (tooltip (:analysis @state)))
      (getAlignment [_] Component/CENTER_ALIGNMENT))))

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
