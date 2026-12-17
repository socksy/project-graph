;; Copy to mine/config.cljs in the directory you start the server from. Everything here can also
;; be set in the app (SPC s), which wins over this file. Every key is optional; see
;; platform/default_config.cljs and each component's :settings for the rest.
(ns config)

(def config
  {;; The components to run: shared ones in components/, your own in mine/
   ;; :components ["components/theme" "components/tickets" "components/linear" ... "mine/my-commands"]
   :code-dir "/Users/you/code"
   :terminal "kitty"
   :philosophy-file "/Users/you/notes/design.md"
   :review-skill "simpler-review"
   :explain-skill "grok"
   :inbox-name "Work Inbox"})
