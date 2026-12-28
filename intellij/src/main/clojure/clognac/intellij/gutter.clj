(ns clognac.intellij.gutter
  "An icon in the gutter, on the first line of each unhealthy function."
  (:require [clognac.summary :as summary])
  (:import [clognac.intellij GutterIcon]
           [com.intellij.openapi.editor Document]
           [com.intellij.openapi.editor.impl DocumentMarkupModel]
           [com.intellij.openapi.editor.markup HighlighterLayer RangeHighlighter]
           [com.intellij.openapi.project Project]))

(set! *warn-on-reflection* true)

(defn mark!
  "Replaces the icons of a document by those of its `unhealthy` functions. To be
  called from the UI thread.

  Between two analyses, the editor moves the icons with the text."
  [^Project project ^Document document unhealthy]
  (let [markup (DocumentMarkupModel/forDocument document project true)]
    (doseq [^RangeHighlighter mark (.getAllHighlighters markup)
            :when (instance? GutterIcon (.getGutterIconRenderer mark))]
      (.removeHighlighter markup mark))
    (doseq [{:keys [line] :as function} unhealthy
            ;; the text may have become shorter since the analysis
            :when (<= line (.getLineCount document))]
      (.setGutterIconRenderer (.addLineHighlighter markup nil (int (dec line)) HighlighterLayer/WEAK_WARNING)
                              (GutterIcon. (str "Clognac: " (summary/why function)))))))
