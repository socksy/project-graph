;; What a system runs unless mine/config.cljs in the working directory says otherwise.
(ns default-config)

(def config
  {:port 8787
   :title "Project graph"
   ;; Components, as paths without .cljs: components/ are shared ones, mine/ are your own
   :components ["components/theme" "components/tickets" "components/linear" "components/github" "components/claude"
                "components/todoist" "components/sources" "components/folds" "components/progress" "components/board"
                "components/menus" "components/zoom"]
   ;; Where your repos are cloned, as <code-dir>/<repo> or <code-dir>/<owner>/<repo>; ~/code if not set
   :code-dir nil
   ;; Repos that live somewhere else, by "owner/name"
   :repos {}
   ;; A file every new Claude session is asked to read first
   :philosophy-file nil
   ;; The Todoist project g i opens
   :inbox-name nil})
