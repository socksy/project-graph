;; The look shared by the other components (colours for light and dark, cards, lanes, charts),
;; and a switch between light and dark that starts from the system's setting.
(ns theme)

(defn- apply-theme! [theme]
  (set! (.. js/document -documentElement -dataset -theme) theme))

;; A toggle lasts until the window closes or the system's setting changes, so a reload after the
;; server restarts keeps it, and a new window starts from the system's setting.
(defn- follow-system! [ctx]
  (let [dark (js/matchMedia "(prefers-color-scheme: dark)")
        system #(if (.-matches dark) "dark" "light")
        record! (fn [t] ((:record! ctx) [{:e "theme" :a "theme/name" :v t}]))]
    (.addEventListener dark "change" (fn [] (js/sessionStorage.removeItem "theme") (record! (system))))
    (record! (or (js/sessionStorage.getItem "theme") (system)))))

(defn- mark-mac-app!
  "In the Mac app the header is the window's toolbar, drawn like a native one."
  [_]
  (when (and (.-__TAURI_INTERNALS__ js/window) (.includes js/navigator.platform "Mac"))
    (.add (.. js/document -documentElement -classList) "mac-app")))

(defn- toggle! [ctx]
  (let [t (if (= "dark" ((:current ctx) "theme" "theme/name")) "light" "dark")]
    (js/sessionStorage.setItem "theme" t)
    ((:record! ctx) [{:e "theme" :a "theme/name" :v t}])))

(def component
  {:name "theme"
   :commands {"toggle-theme" {:run (fn [_ ctx] (toggle! ctx) nil)}}
   :rules '[[(theme ?t) [theme :theme/name ?t]]]
   :page
   {:sources [{:name "theme" :start follow-system!} {:name "mac-app" :start mark-mac-app!}]
    :observers [{:watch "theme" :added (fn [[t] _] (apply-theme! t))}]
    :views [{:name "theme" :slot "controls" :watch "theme"
             :render (fn [[[t]] ctx]
                       [:button {:title "SPC t t" :on-click (fn [] (toggle! ctx))} (if (= "dark" t) "Light mode" "Dark mode")])}]}
   :css ":root{color-scheme:light dark;--canvas:light-dark(#f5eedb,#2f2f2f);--ms:light-dark(#ebe1c7,#282828);--ms-ink:light-dark(#1d2e44,#e8c96a);--node:light-dark(#fbf7ec,#3a3a3a);--ink:light-dark(#1d2e44,#f2ead6);--sub:light-dark(#6b7a8c,#a3b6bf);--line:light-dark(#cfc3a5,#4d5862);--review:light-dark(#7b97b5,#e8c96a);--hot:light-dark(#611c0e,#e8c96a);--mine:light-dark(#9e3a29,#d4694a);--mine-ink:light-dark(#7d2a1c,#f0a184);--theirs:light-dark(#7b97b5,#527886);--theirs-ink:light-dark(#3d5a7d,#a9cad6);--chart-done:light-dark(#123a69,#b4d3fa);--chart-review:light-dark(#2a62ab,#7cb0f0);--chart-draft:light-dark(#5487c9,#4f86cf);--chart-grid:light-dark(#e3d9bf,#3d3d3d);--critical:#dc3c3d;--chart-open:light-dark(#7c9fd3,#3a6496)}
:root[data-theme=light]{color-scheme:light}:root[data-theme=dark]{color-scheme:dark}
*{box-sizing:border-box;min-width:0}
[hidden]{display:none!important}
body{margin:0;background:var(--canvas);color:var(--ink);font:15px/1.5 Inter,system-ui,sans-serif}
header,nav{display:flex;flex-wrap:wrap;gap:10px 14px;align-items:center;padding:12px max(3vw,12px);border-bottom:1px solid var(--line)}
.view-projects{order:-1;margin-right:auto}
h1{font:700 22px/1.1 system-ui,sans-serif;margin:0;flex:1 1 16em}
#find.none{border-color:var(--critical)}
.mac-app #slot-header{position:sticky;top:0;z-index:40;height:52px;flex-wrap:nowrap;gap:4px;padding:0 10px 0 84px;font:13px/1 -apple-system,system-ui,sans-serif;-webkit-user-select:none;user-select:none;background:color-mix(in oklch,var(--canvas) 72%,transparent);-webkit-backdrop-filter:blur(24px) saturate(1.8);backdrop-filter:blur(24px) saturate(1.8);border-bottom:1px solid light-dark(rgb(0 0 0/.1),rgb(0 0 0/.6))}
.mac-app #slot-header h1{font:600 15px/1 -apple-system,system-ui,sans-serif;flex:1 1 auto;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.mac-app #slot-header h1 a{color:inherit;text-decoration:none;cursor:default}
.mac-app #find{width:13em;height:28px;min-height:0;padding:0 8px 0 26px;border:0;border-radius:7px;font:13px -apple-system,system-ui,sans-serif;color:inherit;background:light-dark(rgb(0 0 0/.06),rgb(255 255 255/.1)) url(\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='14' height='14' viewBox='0 0 14 14' fill='none' stroke='%23888' stroke-width='1.6' stroke-linecap='round'%3E%3Ccircle cx='6' cy='6' r='4.5'/%3E%3Cpath d='M9.4 9.4 13 13'/%3E%3C/svg%3E\") no-repeat 8px 50%/13px}
.mac-app #find::placeholder{color:light-dark(rgb(0 0 0/.4),rgb(255 255 255/.4))}
.mac-app #find:focus{outline:3px solid color-mix(in srgb,AccentColor 45%,transparent);outline-offset:0;background-color:light-dark(rgb(0 0 0/.03),rgb(255 255 255/.06))}
.mac-app #find.none{box-shadow:inset 0 0 0 1px var(--critical)}
#find{font:inherit;min-height:36px;padding:0 10px;border-radius:8px;border:1px solid var(--line);background:var(--node);color:var(--ink);width:11em}
h1 a{color:inherit;text-decoration:none}h1 a:hover{text-decoration:underline}
select,nav button{font:inherit;min-height:36px;padding:0 10px;border-radius:8px;border:1px solid var(--line);background:var(--node);color:var(--ink)}
select{appearance:none;-webkit-appearance:none;height:36px;padding-right:30px;background-image:linear-gradient(45deg,transparent 50%,var(--sub) 50%),linear-gradient(135deg,var(--sub) 50%,transparent 50%);background-position:calc(100% - 17px) 55%,calc(100% - 12px) 55%;background-size:5px 5px;background-repeat:no-repeat}
nav button{cursor:pointer}button:focus-visible,select:focus-visible{outline:3px solid var(--hot);outline-offset:2px}
#slot-main{padding:16px max(2vw,8px)}
.ms{border-top:1px solid var(--line);padding:14px 4px 8px;margin:0 auto 8px;max-width:1400px}
.ms.yours{border-top:0;background:color-mix(in oklch,var(--mine) 10%,var(--canvas));border-radius:12px;padding:12px 16px 4px;margin-bottom:20px}
.ms .empty{color:var(--sub);margin:0}
.progress-grid{display:grid;grid-template-columns:minmax(0,1.6fr) minmax(0,1fr);gap:16px 32px;align-items:start}
@media(max-width:800px){.progress-grid{grid-template-columns:minmax(0,1fr)}}
.headline{margin:0;font-size:15px}.pace{margin:2px 0 8px;color:var(--sub);font-size:13px}
.burnup .tip{position:absolute;top:0;pointer-events:none;background:var(--node);border:1px solid var(--line);border-radius:8px;padding:6px 10px;font-size:12px;line-height:1.5;white-space:nowrap;box-shadow:0 4px 14px rgb(0 0 0/.15)}
.burnup .tip b{font-size:13px}.burnup .tip i{display:inline-block;width:12px;height:2px;vertical-align:middle;margin-right:6px}
.table-view{margin-top:6px;font-size:13px;color:var(--sub)}.table-view summary{cursor:pointer}
.table-view table{border-collapse:collapse;margin-top:6px;font-variant-numeric:tabular-nums}.table-view td,.table-view th{padding:2px 12px 2px 0;text-align:right}.table-view td:first-child,.table-view th:first-child{text-align:left}
.meters{list-style:none;margin:0;padding:0;display:grid;gap:12px}
.meters li{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:3px 12px;font-size:13px}
.meters a{color:var(--ink);text-decoration:none;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.meters a:hover{text-decoration:underline}
.meters .num{font-variant-numeric:tabular-nums;color:var(--sub)}
.meter{grid-column:1/-1;display:flex;gap:2px;height:8px;border-radius:99px;background:var(--chart-open);overflow:hidden}
.meter i{display:block;height:100%}.meter i.done{background:var(--chart-done)}.meter i.review{background:var(--chart-review)}.meter i.draft{background:var(--chart-draft)}
.chart-key{display:flex;flex-wrap:wrap;gap:4px 16px;font-size:12px;color:var(--sub);margin-top:4px}
.chart-key i{display:inline-block;width:14px;height:2px;vertical-align:middle;margin-right:6px}
.due{grid-column:1/-1;font-size:12px;color:var(--sub)}.due.late{color:var(--ink)}
.overdue{color:light-dark(#b3261e,#ff7a70);font-weight:600}
.warn-icon{width:13px;height:13px;vertical-align:-2px;margin-right:4px}.warn-icon path{fill:var(--critical)}.warn-icon .mark{fill:none;stroke:#fff;stroke-width:1.8;stroke-linecap:round}
.ms h2{font:700 17px/1.2 system-ui,sans-serif;color:var(--ms-ink);margin:0 0 12px}
.g{display:flex;flex-wrap:wrap;align-items:flex-start;gap:48px;margin-bottom:12px;padding:4px;overflow-x:auto}
.cards{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(230px,100%),1fr));gap:10px}

.mine{--bg:color-mix(in oklch,var(--mine) 24%,var(--node));--edge:var(--mine);--key:var(--mine-ink)}
.theirs{--bg:color-mix(in oklch,var(--theirs) 26%,var(--node));--edge:var(--theirs);--key:var(--theirs-ink)}
.unassigned{--bg:var(--canvas);--edge:var(--line);--key:var(--sub)}
.st-done{opacity:.55}

.lane{margin:0 0 12px}
.lane h3,.lane summary{font:600 12px/1.2 system-ui,sans-serif;color:var(--sub);margin:0 0 6px}
details.lane summary{cursor:pointer}

.card{display:flex;flex-direction:column;gap:1px;text-align:left;font:13px/1.3 Inter,system-ui,sans-serif;color:var(--ink);background:var(--bg);border:1.5px solid var(--edge);border-radius:10px;padding:8px 12px;cursor:pointer;touch-action:none;user-select:none}
.card b{color:var(--key)}
.card{overflow:hidden}
.card .title{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;overflow-wrap:anywhere}
.card small{color:var(--sub);font-size:11px}
.card small.blocked{color:var(--hot);font-weight:600}
.card.rr small{color:var(--hot);font-weight:600}
.card.focused{outline:3px solid var(--hot);outline-offset:2px}


#slot-main.focus .edge,#slot-main.focus .head,#slot-main.focus .card{opacity:.2;transition:opacity .15s}#slot-main.focus .on{opacity:1}

#pie{position:absolute;top:0;left:0;width:290px;height:290px;margin:-145px 0 0 -145px;opacity:0;transform:scale(.75);transition:opacity .1s,transform .1s ease-in;z-index:9;overflow:visible;pointer-events:none}
#pie.on{opacity:1;transform:none;pointer-events:auto;transition:none}
#pie .w{fill:var(--node);stroke:var(--canvas);stroke-width:2}#pie .w.hi{fill:var(--ink)}#pie .w.off{fill:color-mix(in oklch,var(--node) 70%,var(--canvas))}
#pie text{fill:var(--ink);font:600 13px Inter,system-ui,sans-serif;text-anchor:middle;dominant-baseline:middle}
#pie text.sub{font-size:10.5px;font-weight:400;fill:var(--sub)}#pie text.hi{fill:var(--canvas)}#pie text.off{opacity:.4}
#pie .hk{font-weight:800;fill:var(--hot);dominant-baseline:middle}#pie text.hi .hk{fill:inherit}
#pie .hub{fill:var(--canvas);stroke:var(--line)}#pie .t{font-weight:700;font-size:12px}
#ring{position:absolute;top:0;left:0;--s:1;width:calc(490px*var(--s));height:calc(490px*var(--s));margin:calc(-245px*var(--s)) 0 0 calc(-245px*var(--s));opacity:0;transform:translateY(8px);transition:opacity .1s,transform .1s ease-in;z-index:9;overflow:visible;pointer-events:none;filter:drop-shadow(0 calc(8px*var(--s)) calc(10px*var(--s)) rgb(0 0 0/.25))}
#ring.on{opacity:1;transform:none;pointer-events:auto;transition:none}
#ring .w{fill:var(--node);stroke:var(--line);stroke-width:1}
#ring .grp{fill:color-mix(in oklch,var(--ms) 75%,var(--node));stroke:var(--canvas);stroke-width:2}
#ring .w.hi{fill:color-mix(in oklch,var(--mine) 22%,var(--node))}#ring .grp.on{fill:var(--ink)}
#ring .w.off{fill:color-mix(in oklch,var(--node) 60%,var(--canvas))}
#ring text{fill:var(--ink);font:500 11px Inter,system-ui,sans-serif;text-anchor:middle;dominant-baseline:middle;pointer-events:none}
#ring text.k{font:700 15px ui-monospace,Menlo,monospace}#ring text.s{font-size:10px;fill:var(--sub)}
#ring text.on{fill:var(--canvas)}#ring text.off{opacity:.4}
#ring .hub{fill:var(--canvas);stroke:var(--line)}#ring text.t{font-weight:700;font-size:12px;fill:var(--mine-ink)}
#list{position:absolute;z-index:10;background:var(--node);color:var(--ink);border:1px solid var(--line);border-radius:10px;padding:6px;width:min(420px,calc(100vw - 16px));max-height:min(480px,calc(100vh - 16px));overflow-y:auto;box-shadow:0 10px 30px rgb(0 0 0/.25)}
#list button{display:flex;flex-direction:column;width:100%;text-align:left;font:14px/1.3 Inter,system-ui,sans-serif;min-height:44px;padding:6px 10px;border:0;border-radius:6px;background:none;color:inherit;cursor:pointer}
#list h6{margin:10px 10px 4px;padding-top:8px;border-top:1px solid var(--line);font:700 12px/1.2 system-ui,sans-serif;color:var(--ink)}#list h6:first-child{margin-top:2px;padding-top:0;border-top:0}#list button b{font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}#list button small{color:var(--sub);font-size:12px}
#list button:hover,#list button:focus-visible{background:color-mix(in oklch,var(--review) 25%,transparent)}
#list .row{display:flex;align-items:stretch}#list .row button:first-child{flex:1;min-width:0}
#list button.drop{flex:none;width:36px;align-items:center;justify-content:center;font-size:18px;color:var(--sub);opacity:0}
#list .row:hover button.drop,#list .row:focus-within button.drop{opacity:1}#list button.drop:hover{color:var(--ink)}
.agent-mark{display:inline-block;width:12px;height:12px;margin-right:6px;vertical-align:-1px;border-radius:50%;background:var(--sub);-webkit-mask:center/contain no-repeat;mask:center/contain no-repeat}
#list .hint{margin:4px 10px 2px;color:var(--sub);font:12px Inter,system-ui,sans-serif}
#keys{position:fixed;left:14px;bottom:10px;z-index:12;display:flex;align-items:baseline;gap:6px;color:var(--sub);font:14px/1.2 Inter,system-ui,sans-serif;padding:3px 8px;border-radius:6px;background:color-mix(in oklch,var(--canvas) 70%,transparent);-webkit-backdrop-filter:blur(6px);backdrop-filter:blur(6px);pointer-events:none;transition:opacity .3s}
#keys kbd{font:600 14px ui-monospace,Menlo,monospace;color:var(--ink)}
#keys.fading{opacity:0}#keys .bad{color:light-dark(#b3261e,#ff7a70)}
#whichkey:not([hidden])~#keys{display:none}
#peek{position:absolute;z-index:8;width:min(440px,calc(100vw - 24px));max-height:min(70vh,560px);overflow:auto;background:var(--node);color:var(--ink);border:1px solid var(--line);border-radius:12px;padding:14px 18px;box-shadow:0 12px 32px rgb(0 0 0/.18);font:14px/1.5 Inter,system-ui,sans-serif}
#peek:not([hidden]){animation:grow .14s ease-out}
#peek .meta{font-size:12px;color:var(--sub);display:flex;flex-wrap:wrap;gap:4px 10px}#peek .meta b{color:var(--mine-ink)}
#peek h3{font:600 16px/1.3 Inter,system-ui,sans-serif;margin:4px 0 10px}
#peek h4{font-size:14px;margin:12px 0 4px}#peek p{margin:0 0 8px}#peek ul{margin:0 0 8px;padding-left:20px}
#peek pre{background:var(--canvas);border-radius:6px;padding:8px 10px;overflow-x:auto;font:12px/1.45 ui-monospace,Menlo,monospace}
#peek code{font:12px ui-monospace,Menlo,monospace;background:var(--canvas);padding:1px 4px;border-radius:4px}#peek pre code{background:none;padding:0}
#peek .none{color:var(--sub);font-style:italic}
#whichkey{position:fixed;left:0;right:0;bottom:0;z-index:12;display:flex;flex-wrap:wrap;gap:6px 22px;padding:10px max(3vw,12px);background:var(--ink);color:var(--canvas);font:13px/1.4 ui-monospace,Menlo,monospace}
#whichkey kbd{color:light-dark(#e8c96a,#7a4e00);font:inherit;font-weight:700}
#whichkey section{display:flex;flex-direction:column;gap:1px}#whichkey h5{margin:0 0 3px;font:600 11px Inter,system-ui,sans-serif;letter-spacing:.04em;text-transform:uppercase;opacity:.7}
#toast{position:fixed;left:50%;bottom:24px;transform:translate(-50%,20px);background:var(--ink);color:var(--canvas);padding:10px 16px;border-radius:10px;font-size:14px;opacity:0;transition:.2s;pointer-events:none;max-width:min(620px,92vw);z-index:11}
#toast.on{opacity:1;transform:translate(-50%,0)}
#list:not([hidden]){animation:grow .14s ease-out;transform-origin:24px 24px}
#whichkey:not([hidden]){animation:rise .14s ease-out}
#palette{position:fixed;left:0;right:0;top:18vh;margin-inline:auto;z-index:10;width:min(520px,calc(100vw - 16px));background:var(--node);color:var(--ink);border:1px solid var(--line);border-radius:12px;padding:6px;box-shadow:0 10px 30px rgb(0 0 0/.25)}
#palette:not([hidden]){animation:rise .14s ease-out}
#palette input{width:100%;box-sizing:border-box;font:15px Inter,system-ui,sans-serif;padding:8px 10px;border:0;border-bottom:1px solid var(--line);background:none;color:inherit;outline:none}
#palette-for{margin:0;padding:6px 10px 2px;font:12px Inter,system-ui,sans-serif;color:var(--sub);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
#palette-list{max-height:min(420px,60vh);overflow-y:auto;padding-top:4px}
#palette button{display:flex;justify-content:space-between;align-items:baseline;gap:12px;width:100%;text-align:left;font:13px/1.3 ui-monospace,Menlo,monospace;padding:7px 10px;border:0;border-radius:6px;background:none;color:inherit;cursor:pointer}
#palette button small{color:var(--sub);font-size:11px;white-space:nowrap}
#palette button.sel{background:color-mix(in oklch,var(--review) 25%,transparent)}#palette button.off{opacity:.45}
#palette .none{color:var(--sub);padding:8px 10px;margin:0}
@keyframes grow{from{opacity:0;transform:scale(.96)}}
@keyframes rise{from{opacity:0;transform:translateY(6px)}}
@media(prefers-reduced-motion:reduce){*{transition:none!important;animation:none!important}}
.graph{position:relative;flex:none;margin-inline:auto}
.graph > svg{position:absolute;inset:0;overflow:visible;pointer-events:none}
.graph .edge{fill:none;stroke:var(--line);stroke-width:1.4}
.graph .edge.open{stroke:var(--hot);stroke-width:2}
.graph .edge.outside{stroke-dasharray:5 4}
.graph .card.stub{--bg:transparent;--edge:var(--line);--key:var(--sub);--hot:var(--sub);color:var(--sub);border-style:solid}"})
