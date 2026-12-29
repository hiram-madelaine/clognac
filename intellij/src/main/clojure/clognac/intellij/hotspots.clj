(ns clognac.intellij.hotspots
  "The unhealthy files of the project and their functions, in the tool window
  that `HotspotsToolWindow` declares."
  (:require [clognac.filters :as filters]
            [clognac.intellij.popup :as popup]
            [clognac.project :as project]
            [clognac.summary :as summary]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [com.github.ericdallo.clj4intellij.app-manager :as app]
            [com.github.ericdallo.clj4intellij.tasks :as tasks])
  (:import [clognac.intellij HotspotRenderer]
           [com.intellij.icons AllIcons$Actions AllIcons$General]
           [com.intellij.ide DataManager]
           [com.intellij.openapi.actionSystem CommonDataKeys DataProvider]
           [com.intellij.openapi.progress ProgressIndicator]
           [com.intellij.openapi.project DumbAwareAction Project]
           [com.intellij.openapi.vfs LocalFileSystem]
           [com.intellij.openapi.wm ToolWindow]
           [com.intellij.pom Navigatable]
           [com.intellij.ui ScrollPaneFactory SimpleColoredComponent SimpleTextAttributes TreeSpeedSearch]
           [com.intellij.ui.components ActionLink]
           [com.intellij.ui.content ContentFactory]
           [com.intellij.ui.treeStructure Tree]
           [com.intellij.util Consumer EditSourceOnDoubleClickHandler EditSourceOnEnterKeyHandler]
           [com.intellij.util.ui JBUI$Borders JBUI$Panels UIUtil WrapLayout]
           [java.awt Component FlowLayout]
           [java.awt.event ActionListener]
           [java.util List]
           [java.util.function Function]
           [javax.swing JLabel JPanel]
           [javax.swing.tree DefaultMutableTreeNode DefaultTreeModel TreePath]))

(set! *warn-on-reflection* true)

;; ---------------------------------------------------------------- rows

(defn- rows
  "The row of a file, then those under it: what the project knows of the file,
  and its unhealthy functions.

  A row has a `:name` and `:details`, in grey, and leads to a `:line` of `:file`.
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
     (for [{:keys [name line] :as function} unhealthy]
       {:name name, :details (summary/why function), :file file, :line line}))))

(defn- tree-model ^DefaultTreeModel [counted hotspots]
  (let [root (DefaultMutableTreeNode.)]
    (doseq [hotspot hotspots
            :let [[file & under] (map #(DefaultMutableTreeNode. %) (rows counted hotspot))]]
      (.add root file)
      (run! #(.add ^DefaultMutableTreeNode file %) under))
    (DefaultTreeModel. root)))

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

;; ---------------------------------------------------------------- state

;; The state of a tool window, only changed from the UI thread, holds:
;; - `:hotspots`: those of the last analysis, whatever the filters;
;; - `:trend`: a line on the last 12 months of the project, nil when it is younger;
;; - `:message`: what to show without any;
;; - `:running?`: is there an analysis under way?
;; - `:chosen`: what the filters keep, see `clognac.filters`.

(defn- show-progress! [^Tree tree {:keys [hotspots ^String message running? chosen]}]
  (.setPaintBusy tree (boolean running?))
  (.setText (.getEmptyText tree) (if (and (seq chosen) (seq hotspots))
                                   (str "No unhealthy function: "
                                        (str/join ", " (keep #(filters/in-words % chosen) filters/FILTERS)))
                                   message)))

(defn- show-filter! [{:keys [by ^ActionLink choose ^ActionLink clear]} {:keys [hotspots chosen]}]
  (let [words (filters/in-words by chosen)]
    (.setText choose (or words (:label by)))
    (.setForeground choose (if words (UIUtil/getLabelForeground) (UIUtil/getContextHelpForeground)))
    (.setEnabled choose (boolean (seq (filters/options by chosen hotspots))))
    ;; still there when it is used, to clear it
    (.setVisible (.getParent choose) (or (some? words) (filters/useful? by hotspots)))
    (.setVisible clear (some? words))))

(defn- show-hotspots!
  "Fills the tree with the hotspots that pass the filters, and updates these."
  [^Tree tree links {:keys [hotspots chosen] :as state}]
  (.setModel tree (tree-model (summary/IN-WORDS (:violation chosen) "unhealthy")
                              (filters/narrow chosen hotspots)))
  (run! #(show-filter! % state) links))

(defn- show-trend! [^JLabel label {:keys [trend]}]
  (.setText label trend)
  ;; whole, when the tool window is narrow
  (.setToolTipText label trend)
  (.setVisible label (some? trend)))

(defn- show-changes!
  "Shows the state each time it changes. The tree is only filled again when its
  rows change: that collapses it."
  [tree links trend state]
  (add-watch state ::show
             (fn [_ _ before after]
               (when (not= (map before [:hotspots :chosen]) (map after [:hotspots :chosen]))
                 (show-hotspots! tree links after))
               (show-trend! trend after)
               (show-progress! tree after))))

;; ---------------------------------------------------------------- actions

(defn- selected-place
  "Where the selected row leads, nil without a selection."
  ^Navigatable [^Project project ^Tree tree]
  (when-let [{:keys [file line]} (some-> (.getSelectionPath tree) (row-at))]
    (when-let [virtual-file (.findFileByPath (LocalFileSystem/getInstance) (str (.getBasePath project) "/" file))]
      (popup/place project virtual-file line))))

(defn- navigable!
  "Goes to the selected row on a double click, Enter or *Jump to Source*. The IDE
  asks the tree where to: a double click on a file only expands it."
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
         (let [analyzed (analyze root)]
           (app/invoke-later!
            {:invoke-fn #(when-not (.isDisposed project)
                           (swap! state merge analyzed {:running? false}))})))))))

(defn create!
  "Fills the tool window, the first time it opens."
  [^Project project ^ToolWindow tool-window]
  (let [tree    (Tree.)
        state   (atom {:chosen {}})
        links   (doall (filter-links state))
        trend   (doto (JLabel.)
                  (.setBorder (JBUI$Borders/empty 4 8)))
        refresh (DumbAwareAction/create "Refresh" AllIcons$Actions/Refresh
                                        (reify Consumer
                                          (consume [_ _] (refresh! project state))))
        panel   (doto (JBUI$Panels/simplePanel (ScrollPaneFactory/createScrollPane tree true))
                  (.addToTop (filter-bar links))
                  (.addToBottom trend))
        content (.createContent (ContentFactory/getInstance) panel nil false)]
    (show-hotspots! tree links @state)
    (show-trend! trend @state)
    (show-changes! tree links trend state)
    (.setRootVisible tree false)
    (.setShowsRootHandles tree true)
    (.setCellRenderer tree (HotspotRenderer. render!))
    ;; typing also finds the functions of the files that are collapsed
    (TreeSpeedSearch/installOn tree true (reify Function
                                           (apply [_ path]
                                             (let [{:keys [name details]} (row-at path)]
                                               (str name "  " details)))))
    (navigable! project tree)
    (.setTitleActions tool-window ^List (list refresh))
    (.addContent (.getContentManager tool-window) content)
    (refresh! project state)))
