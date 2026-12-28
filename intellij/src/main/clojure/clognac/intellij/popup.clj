(ns clognac.intellij.popup
  "A list of places in the code: choosing one goes there."
  (:import [com.intellij.openapi.fileEditor OpenFileDescriptor]
           [com.intellij.openapi.project Project]
           [com.intellij.openapi.ui.popup JBPopupFactory ListPopup]
           [com.intellij.openapi.ui.popup.util BaseListPopupStep]
           [java.util List]))

(set! *warn-on-reflection* true)

(defn places
  "The popup of `places`, `{:text :file :line}`, where `:file` is a VirtualFile.
  Typing filters them. `title` may be nil."
  ^ListPopup [^Project project ^String title places]
  (.createListPopup
   (JBPopupFactory/getInstance)
   (proxy [BaseListPopupStep] [title ^List (vec places)]
     (getTextFor [place] (:text place))
     (isSpeedSearchEnabled [] true)
     (onChosen [{:keys [file line]} _final?]
       ;; once the popup is closed; the editor counts from 0
       (.doFinalStep ^BaseListPopupStep this
                     #(.navigate (OpenFileDescriptor. project file (int (dec line)) (int 0)) true))))))
