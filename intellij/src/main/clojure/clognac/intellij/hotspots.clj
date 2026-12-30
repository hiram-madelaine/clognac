(ns clognac.intellij.hotspots
  "The unhealthy files of the project and their functions, in the tool window
  that `HotspotsToolWindow` declares."
  (:require [clognac.filters :as filters]
            [clognac.intellij.popup :as popup]
            [clognac.intellij.settings :as settings]
            [clognac.project :as project]
            [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [com.github.ericdallo.clj4intellij.app-manager :as app]
            [com.github.ericdallo.clj4intellij.tasks :as tasks])
  (:import [clognac.intellij HotspotRenderer]
           [com.intellij.icons AllIcons$Actions AllIcons$General]
           [com.intellij.ide CommonActionsManager DataManager]
           [com.intellij.openapi.actionSystem CommonDataKeys DataProvider]
           [com.intellij.openapi.fileEditor FileEditorManager FileEditorManagerListener]
           [com.intellij.openapi.progress ProgressIndicator]
           [com.intellij.openapi.project DumbAwareAction Project]
           [com.intellij.openapi.vfs VirtualFile]
           [com.intellij.openapi.wm ToolWindow]
           [com.intellij.pom Navigatable]
           [com.intellij.ui EditorNotificationPanel EditorNotificationPanel$Status ScrollPaneFactory
            SearchTextField SimpleColoredComponent SimpleTextAttributes TreeSpeedSearch]
           [com.intellij.ui.components ActionLink]
           [com.intellij.ui.content ContentFactory]
           [com.intellij.ui.treeStructure Tree]
           [com.intellij.util Consumer EditSourceOnDoubleClickHandler EditSourceOnEnterKeyHandler]
           [com.intellij.util.ui JBUI$Borders JBUI$Panels UIUtil WrapLayout]
           [com.intellij.util.ui.tree TreeUtil]
           [java.awt Component FlowLayout]
           [java.awt.event ActionListener]
           [java.util List]
           [java.util.function Function]
           [javax.swing JLabel JPanel]
           [javax.swing.event DocumentListener]
           [javax.swing.tree DefaultMutableTreeNode DefaultTreeModel TreePath]))

(set! *warn-on-reflection* true)

;; ---------------------------------------------------------------- rows

(defn- rows
  "The row of a file, then those under it: what the project knows of the file, the
  files that change with it, and its unhealthy functions.

  A row has a `:name` and `:details`, in grey, and leads to a `:line` of `:file`,
  or to a `:partner`: not a `:file`, for the row not to be taken for its own.
  `counted` is what the functions are: unhealthy, or the violation chosen."
  [counted {:keys [file unhealthy] :as hotspot}]
  (let [path       (io/file file)
        first-line (:line (first unhealthy))]
    (concat
     [{:name    (.getName path)
       :details (str/join "  " (remove nil? [(str (count unhealthy) " " counted) (.getParent path)]))
       :file    file
       :line    first-line}
      {:details (summary/context hotspot), :file file, :line first-line}]
     (for [[path :as partner] (summary/partners hotspot)]
       {:details (summary/partner partner), :partner path})
     (for [{:keys [name line] :as function} unhealthy]
       {:name name, :details (summary/why function), :file file, :line line}))))

(defn- node
  "A row in the tree, with the nodes under it."
  ^DefaultMutableTreeNode [row under]
  (let [node (DefaultMutableTreeNode. row)]
    (run! #(.add node ^DefaultMutableTreeNode %) under)
    node))

(defn- file-node
  "A file, with its `rows` under it."
  [counted hotspot]
  (let [[file & under] (rows counted hotspot)]
    (node file (map #(node % nil) under))))

(defn- module-node
  "Its row leads nowhere: it has no `:file`."
  [counted {:keys [name unhealthy hotspots]}]
  (node {:name    name
         :details (str unhealthy " " counted "  " (summary/counted (count hotspots) "file"))}
        (map #(file-node counted %) hotspots)))

(defn- tree-model
  "The files, under their modules when `modules?`."
  ^DefaultTreeModel [counted modules? hotspots]
  (DefaultTreeModel.
   (node nil (if modules?
               (map #(module-node counted %) (filters/by-module hotspots))
               (map #(file-node counted %) hotspots)))))

(defn- row-at [^TreePath path]
  (.getUserObject ^DefaultMutableTreeNode (.getLastPathComponent path)))

(defn- render! [^SimpleColoredComponent cell ^DefaultMutableTreeNode node]
  (let [{:keys [name details]} (.getUserObject node)]
    (when name
      (.append cell (str name "  ") SimpleTextAttributes/REGULAR_ATTRIBUTES))
    (when details
      (.append cell ^String details SimpleTextAttributes/GRAYED_ATTRIBUTES))))

;; ---------------------------------------------------------------- filters

(defn- link
  "Some text to click, before its icon: `on-click` receives the link."
  ^ActionLink [text icon on-click]
  (doto (ActionLink. ^String text (reify ActionListener
                                    (actionPerformed [_ event] (on-click (.getSource event)))))
    (.setIcon icon true)
    ;; its color says that it is disabled
    (.setAutoHideOnDisable false)))

(defn- filter-links
  "For each filter, `:choose` lists its values and `:clear` stops using it."
  [state]
  (for [{:keys [id label help] :as by} filters/FILTERS
        :let [options #(filters/options by (:chosen @state) (:hotspots @state))
              choose! #(swap! state assoc-in [:chosen id] (:value %))]]
    {:by     by
     :choose (doto (link label AllIcons$General/ArrowDown
                         (fn [^Component choose]
                           (.showUnderneathOf (popup/choices (options) choose!) choose)))
               (.setToolTipText help))
     :clear  (doto (link "" AllIcons$Actions/Close (fn [_] (swap! state update :chosen dissoc id)))
               (.setToolTipText (str "Clear the filter: " label)))}))

(defn- search-field
  "Filters by name, while it is typed."
  ^SearchTextField [state]
  (let [help    "File or function"
        field   (SearchTextField. false)
        search! (fn []
                  (let [text (str/trim (.getText field))]
                    (swap! state update :chosen #(if (= "" text) (dissoc % :name) (assoc % :name text)))))]
    (doto (.getTextEditor field)
      (-> (.getEmptyText) (.setText help))
      (-> (.getAccessibleContext) (.setAccessibleName help)))
    (.addDocumentListener field (reify DocumentListener
                                  (insertUpdate [_ _] (search!))
                                  (removeUpdate [_ _] (search!))
                                  (changedUpdate [_ _])))
    field))

(defn- filter-bar
  "On several lines when the tool window is narrow."
  ^JPanel [links]
  (let [bar (JPanel. (WrapLayout. FlowLayout/LEADING))]
    (.add bar (JLabel. AllIcons$General/Filter))
    (doseq [{:keys [choose clear]} links]
      ;; together, to stay on the same line
      (.add bar (doto (JPanel. (FlowLayout. FlowLayout/LEADING 2 0))
                  (.add ^Component choose)
                  (.add ^Component clear))))
    bar))

;; ---------------------------------------------------------------- editor

(defn- path-to
  "The path in the tree to the first row that leads to a file, that of the file
  itself. nil without any."
  ^TreePath [project ^Tree tree ^VirtualFile file]
  (let [root ^DefaultMutableTreeNode (.getRoot (.getModel tree))]
    (some->> (enumeration-seq (.preorderEnumeration root))
             (some (fn [^DefaultMutableTreeNode node]
                     (when (= (.getPath file) (popup/full-path project (:file (.getUserObject node))))
                       node)))
             (TreeUtil/getPathFromRoot))))

(defn- reveal!
  "Expands a file in the tree and selects it, without taking the focus. Does nothing
  when it is not there: no file, a healthy one, or one that the filters leave out.
  Nor when the settings say not to.

  When one of its functions is selected, it stays so: going to a function from
  the tree also selects its file in the editor."
  [project ^Tree tree file]
  (when-let [path (when (and file (settings/follow-editor? project))
                    (path-to project tree file))]
    (.expandPath tree path)
    (when-not (.isDescendant path (.getSelectionPath tree))
      (TreeUtil/selectPaths tree ^List (list path)))))

(defn- follow-editor!
  "Reveals each file that the editor selects, as long as the tool window is there."
  [^Project project ^ToolWindow tool-window tree]
  (-> (.getMessageBus project)
      (.connect (.getDisposable tool-window))
      (.subscribe FileEditorManagerListener/FILE_EDITOR_MANAGER
                  (reify FileEditorManagerListener
                    (selectionChanged [_ event] (reveal! project tree (.getNewFile event)))))))

;; ---------------------------------------------------------------- outdated

(defn- outdated-banner
  "Offers to `refresh` the hotspots."
  ^EditorNotificationPanel [refresh]
  (doto (EditorNotificationPanel. EditorNotificationPanel$Status/Warning)
    (.setText "The thresholds have changed")
    (.createActionLabel "Refresh" ^Runnable refresh)))

(defn- show-outdated!
  "Shows the banner when the thresholds are no longer those of the last analysis.
  Not while another one is running: its end tells whether they changed meanwhile."
  [project ^Component banner {:keys [running? thresholds]}]
  (.setVisible banner (and (not running?)
                           (some? thresholds)
                           (not= thresholds (settings/thresholds project)))))

;; ---------------------------------------------------------------- state

;; The state of a tool window, only changed from the UI thread, holds:
;; - `:hotspots`: those of the last analysis, whatever the filters;
;; - `:trend`: a line on the last 12 months of the project, nil when it is younger;
;; - `:message`: what to show without any;
;; - `:thresholds`: those of the last analysis, nil before the first one;
;; - `:running?`: is there an analysis under way?
;; - `:chosen`: what the filters keep, see `clognac.filters`.

(defn- show-progress! [^Tree tree {:keys [hotspots ^String message running? chosen]}]
  (.setPaintBusy tree (boolean running?))
  (.setText (.getEmptyText tree) (if (and (seq chosen) (seq hotspots))
                                   (str "No unhealthy function: " (filters/all-in-words chosen))
                                   message)))

(defn- show-filter! [{:keys [by ^ActionLink choose ^ActionLink clear]} {:keys [hotspots chosen]}]
  (let [words (filters/in-words by chosen)]
    (.setText choose (or words (:label by)))
    (.setForeground choose (if words (UIUtil/getLabelForeground) (UIUtil/getContextHelpForeground)))
    (.setEnabled choose (boolean (seq (filters/options by chosen hotspots))))
    ;; still there when it is used, to clear it
    (.setVisible (.getParent choose) (or (some? words) (filters/useful? by hotspots)))
    (.setVisible clear (some? words))))

(defn- expand!
  "Expands the rows that are `wanted?`."
  [^Tree tree wanted?]
  ;; from the last one: the rows of the others do not move
  (doseq [index (range (dec (.getRowCount tree)) -1 -1)
          :when (wanted? (row-at (.getPathForRow tree (int index))))]
    (.expandRow tree (int index))))

(defn- show-hotspots!
  "Fills the tree with the hotspots that pass the filters, and updates these.
  The filters do not change whether the files are shown by module. A file is
  expanded when what is searched is not its name, but that of its functions."
  [^Tree tree links {:keys [hotspots chosen] :as state}]
  (.setModel tree (tree-model (summary/IN-WORDS (:violation chosen) "unhealthy")
                              (filters/several-modules? hotspots)
                              (filters/narrow chosen hotspots)))
  ;; the modules, then the files under them
  (expand! tree (comp nil? :file))
  (when-let [text (:name chosen)]
    (expand! tree #(some->> (:file %) (filters/named? text) (not))))
  (run! #(show-filter! % state) links))

(defn- show-trend! [^JLabel label {:keys [trend]}]
  (.setText label trend)
  ;; whole, when the tool window is narrow
  (.setToolTipText label trend)
  (.setVisible label (some? trend)))

(defn- show-changes!
  "Shows the state each time it changes. The tree is only filled again when its
  rows change: that collapses its files, but the one being read."
  [project tree links trend banner state]
  (add-watch state ::show
             (fn [_ _ before after]
               (when (not= (map before [:hotspots :chosen]) (map after [:hotspots :chosen]))
                 (show-hotspots! tree links after)
                 (reveal! project tree (first (.getSelectedFiles (FileEditorManager/getInstance project)))))
               (show-trend! trend after)
               (show-outdated! project banner after)
               (show-progress! tree after))))

;; ---------------------------------------------------------------- actions

(defn- selected-place
  "Where the selected row leads, nil without a selection or for a module."
  ^Navigatable [^Project project ^Tree tree]
  (let [{:keys [file partner line]} (some-> (.getSelectionPath tree) (row-at))]
    (when-let [virtual-file (some->> (or file partner) (popup/project-file project))]
      (popup/place project virtual-file line))))

(defn- navigable!
  "Goes to the selected row on a double click, Enter or *Jump to Source*. The IDE
  asks the tree where to: a double click on a module or a file only expands it."
  [project ^Tree tree]
  (DataManager/registerDataProvider
   tree
   (reify DataProvider
     (getData [_ id]
       (when (.is CommonDataKeys/NAVIGATABLE_ARRAY id)
         (when-let [place (selected-place project tree)]
           (into-array Navigatable [place]))))))
  (EditSourceOnDoubleClickHandler/install tree)
  (EditSourceOnEnterKeyHandler/install tree))

(defn- analyze
  "The `:hotspots` of the project, its `:trend`, and the `:message` to show
  without any hotspot."
  [root]
  (try
    (let [trend (project/trend root (project/analyze root))]
      {:hotspots (project/hotspots (:analyses trend))
       :trend    (summary/trend trend)
       :message  "No unhealthy function in the project"})
    (catch Exception e
      {:hotspots nil
       :trend    nil
       :message  (str "The project is not analyzed: " (ex-message e))})))

(defn- refresh!
  "Analyzes the project in the background, on what is saved. To be called from
  the UI thread. Does nothing while an analysis is running."
  [^Project project state]
  (when-let [root (.getBasePath project)]
    (when-not (:running? @state)
      (swap! state assoc :running? true :message "Looking for hotspots...")
      (tasks/run-background-task!
       project "Clognac: looking for hotspots"
       (fn [^ProgressIndicator _]
         (let [thresholds (settings/thresholds project)
               analyzed   (binding [source/*thresholds* thresholds] (analyze root))]
           (app/invoke-later!
            {:invoke-fn #(when-not (.isDisposed project)
                           (swap! state merge analyzed {:thresholds thresholds, :running? false}))})))))))

(defn create!
  "Fills the tool window, the first time it opens."
  [^Project project ^ToolWindow tool-window]
  (let [tree    (Tree.)
        state   (atom {:chosen {}})
        links   (doall (filter-links state))
        trend   (doto (JLabel.)
                  (.setBorder (JBUI$Borders/empty 4 8)))
        banner  (outdated-banner #(refresh! project state))
        actions (CommonActionsManager/getInstance)
        refresh (DumbAwareAction/create "Refresh" AllIcons$Actions/Refresh
                                        (reify Consumer
                                          (consume [_ _] (refresh! project state))))
        listed  (doto (JBUI$Panels/simplePanel (ScrollPaneFactory/createScrollPane tree true))
                  (.addToTop banner))
        panel   (doto (JBUI$Panels/simplePanel listed)
                  (.addToTop (doto (JBUI$Panels/simplePanel (filter-bar links))
                               (.addToTop (search-field state))))
                  (.addToBottom trend))
        content (.createContent (ContentFactory/getInstance) panel nil false)]
    (show-hotspots! tree links @state)
    (show-trend! trend @state)
    (show-outdated! project banner @state)
    (show-changes! project tree links trend banner state)
    (settings/on-change! project (.getDisposable tool-window) #(show-outdated! project banner @state))
    (.setRootVisible tree false)
    (.setShowsRootHandles tree true)
    (.setCellRenderer tree (HotspotRenderer. render!))
    ;; typing also finds the functions of the files that are collapsed
    (TreeSpeedSearch/installOn tree true (reify Function
                                           (apply [_ path]
                                             (let [{:keys [name details]} (row-at path)]
                                               (str name "  " details)))))
    (navigable! project tree)
    (follow-editor! project tool-window tree)
    (.setTitleActions tool-window ^List (list (.createExpandAllHeaderAction actions tree)
                                               (.createCollapseAllHeaderAction actions tree)
                                               refresh))
    (.addContent (.getContentManager tool-window) content)
    (refresh! project state)))
