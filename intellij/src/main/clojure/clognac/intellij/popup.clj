(ns clognac.intellij.popup
  "Lists to choose from, such as places in the code: choosing one goes there."
  (:import [com.intellij.openapi.fileEditor OpenFileDescriptor]
           [com.intellij.openapi.project Project]
           [com.intellij.openapi.ui.popup JBPopupFactory ListPopup]
           [com.intellij.openapi.ui.popup.util BaseListPopupStep]
           [java.util List]))

(set! *warn-on-reflection* true)

(defn place
  "A line of a VirtualFile, where to navigate."
  ^OpenFileDescriptor [^Project project file line]
  ;; the editor counts from 0
  (OpenFileDescriptor. project file (int (dec line)) (int 0)))

(defn choices
  "The popup of `items`, each one shown as its `:text`: `choose!` receives the
  chosen one. Typing filters them."
  ^ListPopup [items choose!]
  (.createListPopup
   (JBPopupFactory/getInstance)
   (proxy [BaseListPopupStep] [nil ^List (vec items)]
     (getTextFor [item] (:text item))
     (isSpeedSearchEnabled [] true)
     (onChosen [item _final?]
       ;; once the popup is closed
       (.doFinalStep ^BaseListPopupStep this #(choose! item))))))

(defn places
  "The popup of `places`, `{:text :file :line}`, where `:file` is a VirtualFile."
  ^ListPopup [project places]
  (choices places (fn [{:keys [file line]}] (.navigate (place project file line) true))))
