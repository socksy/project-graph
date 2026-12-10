;; What a system runs unless mine/config.cljs in the working directory says otherwise.
(ns default-config)

(def config
  {:port 8787
   :title "Project graph"
   ;; Components, as paths without .cljs: components/ are shared ones, mine/ are your own
   :components ["components/linear"]})
