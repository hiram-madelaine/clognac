(ns clognac.intellij.settings
  "What each project can change, in the page of the settings that `SettingsPage`
  declares.

  Only the plugin follows it: the command line and the clj-kondo hook stay with
  `clognac.source/THRESHOLDS`."
  (:require [clognac.source :as source])
  (:import [com.intellij.ide.util PropertiesComponent]
           [com.intellij.openapi Disposable]
           [com.intellij.openapi.options Configurable]
           [com.intellij.openapi.project Project]
           [com.intellij.ui JBIntSpinner]
           [com.intellij.ui.components JBCheckBox JBLabel]
           [com.intellij.util.messages Topic]
           [com.intellij.util.ui FormBuilder UIUtil$ComponentStyle UIUtil$FontColor]
           [javax.swing JComponent JPanel]))

(set! *warn-on-reflection* true)

;; ---------------------------------------------------------------- saved

(def ^:private RULES
  "The thresholds that can be changed, in the order to show them."
  [{:rule  :lines
    :label "Too long, more lines than:"
    :help  "With many conditionals, or a block that nests them. Default: "}
   {:rule  :depth
    :label "Too deep, more levels of conditionals than:"
    :help  "Default: "}
   {:rule  :operators
    :label "Tangled condition, more logical operators than:"
    :help  "When it nests them. Default: "}])

(def ^:private ^String FOLLOW-EDITOR "clognac.follow-editor")

(defn- property
  "The name under which a threshold is saved."
  ^String [rule]
  (str "clognac.threshold." (name rule)))

(defn- properties
  "Those of a project, which the IDE keeps out of Git."
  ^PropertiesComponent [^Project project]
  (PropertiesComponent/getInstance project))

(defn- chosen
  "The thresholds of `RULES` in a project. At least 1, even if the file where the
  IDE saves them says otherwise."
  [project]
  (into {} (for [{:keys [rule]} RULES]
             [rule (max 1 (.getInt (properties project) (property rule) (source/THRESHOLDS rule)))])))

(defn thresholds
  "What to bind `clognac.source/*thresholds*` to, for the files of a project."
  [project]
  (merge source/THRESHOLDS (chosen project)))

(defn follow-editor?
  "Is the file being read to be selected in the hotspots?"
  [project]
  (.getBoolean (properties project) FOLLOW-EDITOR true))

(def ^:private ^Topic THRESHOLDS-CHANGED (Topic. "Clognac thresholds" Runnable))

(defn on-change!
  "Calls `f`, from the UI thread, each time the thresholds of a project change,
  until `owner` is disposed."
  [^Project project ^Disposable owner f]
  (-> (.getMessageBus project)
      (.connect owner)
      (.subscribe THRESHOLDS-CHANGED f)))

(defn- save!
  "What is left as it was by default is not saved: it follows the default."
  [^Project project follow? thresholds]
  (let [before (chosen project)]
    (.setValue (properties project) FOLLOW-EDITOR (boolean follow?) true)
    (doseq [[rule threshold] thresholds]
      (.setValue (properties project) (property rule) (int threshold) (int (source/THRESHOLDS rule))))
    (when (not= before (chosen project))
      (.run ^Runnable (.syncPublisher (.getMessageBus project) THRESHOLDS-CHANGED)))))

;; ---------------------------------------------------------------- shown

(def ^:private NOTE
  (str "<html>The thresholds apply at once to the file being read, to the hotspots when they are refreshed."
       "<br>The command line and the clj-kondo hook keep the default ones.</html>"))

(defn- form ^JPanel [follow spinners]
  (let [builder (.addComponent (FormBuilder/createFormBuilder) follow)]
    (doseq [{:keys [rule help] :as shown} RULES]
      (.addLabeledComponent builder ^String (:label shown) ^JComponent (spinners rule))
      (.addTooltip builder (str help (source/THRESHOLDS rule))))
    (-> builder
        (.addComponent (JBLabel. ^String NOTE UIUtil$ComponentStyle/SMALL UIUtil$FontColor/BRIGHTER) 16)
        (.addComponentFillVertically (JPanel.) 0)
        (.getPanel))))

(defn page
  "The page of the settings of a project."
  ^Configurable [project]
  (let [follow   (JBCheckBox. "Select the file being read in the hotspots")
        spinners (into {} (for [{:keys [rule]} RULES] [rule (JBIntSpinner. 1 1 999)]))
        shown    #(update-vals spinners (fn [^JBIntSpinner spinner] (.getNumber spinner)))]
    (reify Configurable
      (getDisplayName [_] "Clognac")
      (createComponent [_] (form follow spinners))
      (isModified [_]
        (not= [(.isSelected follow) (shown)]
              [(follow-editor? project) (chosen project)]))
      (apply [_] (save! project (.isSelected follow) (shown)))
      (reset [_]
        (.setSelected follow (follow-editor? project))
        (doseq [[rule threshold] (chosen project)]
          (.setNumber ^JBIntSpinner (spinners rule) (int threshold)))))))
