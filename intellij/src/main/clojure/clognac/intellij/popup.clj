(ns clognac.intellij.popup
  "Lists to choose from, such as places in the code: choosing one goes there."
  (:import [com.intellij.openapi.fileEditor OpenFileDescriptor]
           [com.intellij.openapi.project Project]
           [com.intellij.openapi.ui.popup JBPopupFactory ListPopup]
           [com.intellij.openapi.ui.popup.util BaseListPopupStep]
           [com.intellij.openapi.vfs LocalFileSystem VirtualFile]
           [java.util List]))

(set! *warn-on-reflection* true)

(defn full-path
  "The path on the disk of a file of the project."
  [^Project project file]
  (str (.getBasePath project) "/" file))

(defn project-file
  "The VirtualFile of a file of the project, nil when it is no longer there."
  ^VirtualFile [project file]
  (.findFileByPath (LocalFileSystem/getInstance) (full-path project file)))

(defn place
  "A line of a VirtualFile, where to navigate. Without a line, the file as it was
  left: its caret does not move."
  ^OpenFileDescriptor [^Project project ^VirtualFile file line]
  (if line
    ;; the editor counts from 0
    (OpenFileDescriptor. project file (int (dec line)) (int 0))
    (OpenFileDescriptor. project file)))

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
  "The popup of `places`, `{:text :file :line}`, where `:file` is a VirtualFile:
  see `place`."
  ^ListPopup [project places]
  (choices places (fn [{:keys [file line]}] (.navigate (place project file line) true))))
