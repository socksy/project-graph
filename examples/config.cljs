;; Copy to mine/config.cljs in the directory you start the server from. Every key is optional;
;; see platform/default_config.cljs for the defaults.
(ns config)

(def config
  {;; The components to run: shared ones in components/, your own in mine/
   ;; :components ["components/theme" "components/tickets" "components/linear" ... "mine/my-commands"]
   :code-dir "/Users/you/code"
   :repos {}
   :philosophy-file "/Users/you/code/clojure-talks/PHILOSOPHY_SYNTHESIS.md"
   :inbox-name "Work Inbox"})
