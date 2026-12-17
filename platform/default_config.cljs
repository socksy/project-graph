;; What a system runs unless mine/config.cljs in the working directory says otherwise. Anything
;; else a component lets you change is in its :settings, changed in the app (SPC s), and may also be
;; given here by its key, such as :code-dir, as a default the app's settings override.
(ns default-config)

(def config
  {:port 8787
   :title "Project graph"
   ;; Components, as paths without .cljs: components/ are shared ones, mine/ are your own
   :components ["components/theme" "components/tickets" "components/linear" "components/github"
                "components/agents" "components/claude" "components/codex" "components/opencode" "components/todoist"
                "components/sources" "components/folds" "components/progress" "components/board"
                "components/menus" "components/zoom" "components/settings" "components/tutorial"]})
