// A window on the graph page, with the graph server running for as long as the window is open.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::net::TcpStream;
use std::path::{Path, PathBuf};
use std::process::{Child, Command};
use std::sync::Mutex;
use std::thread::sleep;
use std::time::Duration;
use tauri::menu::{Menu, MenuItem, Submenu};
use tauri::webview::NewWindowResponse;
use tauri::{Manager, RunEvent, Url, WebviewUrl, WebviewWindowBuilder};

const PORT: u16 = 8787;

fn listening() -> bool {
    TcpStream::connect(("127.0.0.1", PORT)).is_ok()
}

/// Starts the server the app carries, with the Node beside its binary (named so it can't stand in
/// for `node` where the app's binaries are on PATH), from `data`; or, in a build
/// without one, from this repo through nix. Through a login shell either way, so the server and
/// the sessions it opens find what's on PATH in a terminal. Leaves a server that is already
/// running alone, and only ever stops the one it started.
fn start_server(resources: Option<PathBuf>, data: PathBuf) -> Option<Child> {
    if listening() {
        return None;
    }
    let shell = std::env::var("SHELL").unwrap_or_else(|_| "/bin/sh".into());
    let bundled = resources.map(|r| r.join("server")).filter(|s| s.exists());
    let mut command = Command::new(shell);
    let dir = match bundled {
        Some(server) => {
            let node = std::env::current_exe().ok()?.with_file_name("project-graph-node");
            command
                .args(["-lc", r#"exec "$0" "$@""#])
                .arg(node)
                .arg(server.join("platform").join("server.mjs"))
                .env("SQUINT_DIR", server.join("node_modules").join("squint-cljs"));
            std::fs::create_dir_all(&data).ok()?;
            data
        }
        None => {
            command.args(["-lc", "exec nix run ."]);
            Path::new(env!("CARGO_MANIFEST_DIR")).parent()?.to_path_buf()
        }
    };
    let log = std::fs::File::options().create(true).append(true).open(dir.join("server.log")).ok()?;
    command.current_dir(dir).stdout(log.try_clone().ok()?).stderr(log).spawn().ok()
}

fn wait_for(server: &mut Option<Child>) {
    while !listening() {
        if let Some(child) = server {
            if child.try_wait().ok().flatten().is_some() {
                return;
            }
        }
        sleep(Duration::from_millis(200));
    }
}

fn is_page(url: &Url) -> bool {
    url.host_str() == Some("127.0.0.1") && url.port() == Some(PORT)
}

/// WebKitGTK zooms the whole window on a touchpad pinch and never tells the page, so the pinch is
/// taken before WebKit sees it and handed to the page's window.pinch, which zooms just the board.
#[cfg(target_os = "linux")]
fn pinch_to_page(view: &webkit2gtk::WebView) {
    use gtk::gdk::{ffi, EventTouchpadPinch};
    use gtk::glib::Propagation;
    use gtk::prelude::*;
    use webkit2gtk::WebViewExt;
    view.connect_event(|view, event| {
        let Some(pinch) = event.downcast_ref::<EventTouchpadPinch>() else {
            return Propagation::Proceed;
        };
        // gdk's binding has no getter for the phase, so it is read from the event itself.
        let raw: &ffi::GdkEventTouchpadPinch = pinch.as_ref();
        let phase = match raw.phase as ffi::GdkTouchpadGesturePhase {
            ffi::GDK_TOUCHPAD_GESTURE_PHASE_BEGIN => "begin",
            ffi::GDK_TOUCHPAD_GESTURE_PHASE_UPDATE => "update",
            _ => return Propagation::Stop,
        };
        let (x, y) = pinch.position();
        let script = format!("window.pinch && window.pinch('{phase}', {}, {x}, {y})", pinch.scale());
        view.evaluate_javascript(&script, None, None, None::<&gtk::gio::Cancellable>, |_| {});
        Propagation::Stop
    });
}

fn main() {
    let app = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .menu(|app| {
            let menu = Menu::default(app)?;
            let reload = MenuItem::with_id(app, "reload", "Reload", true, Some("CmdOrCtrl+R"))?;
            let view = menu.items()?.into_iter().filter_map(|item| item.as_submenu().cloned())
                .find(|submenu| submenu.text().is_ok_and(|text| text == "View"));
            match view {
                Some(view) => view.append(&reload)?,
                None => menu.append(&Submenu::with_items(app, "View", true, &[&reload])?)?,
            }
            Ok(menu)
        })
        .on_menu_event(|app, event| {
            if event.id() == "reload" {
                if let Some(window) = app.get_webview_window("main") {
                    let _ = window.eval("location.reload()");
                }
            }
        })
        .setup(|app| {
            let mut server = start_server(app.path().resource_dir().ok(), app.path().app_data_dir()?);
            wait_for(&mut server);
            app.manage(Mutex::new(server));
            let page = Url::parse(&format!("http://127.0.0.1:{PORT}/"))?;
            // Links to Linear, GitHub and Todoist open in the browser, not in this window.
            let browser = |url: &Url| {
                let _ = tauri_plugin_opener::open_url(url.as_str(), None::<&str>);
            };
            let builder = WebviewWindowBuilder::new(app, "main", WebviewUrl::External(page))
                .title("Project Graph")
                .inner_size(1100.0, 900.0)
                .on_navigation(move |url| is_page(url) || { browser(url); false })
                .on_new_window(move |url, _| {
                    browser(&url);
                    NewWindowResponse::Deny
                });
            // The page's header is the window's toolbar, as in other Mac apps: the traffic lights
            // sit in it and its empty space drags the window.
            #[cfg(target_os = "macos")]
            let builder = builder
                .title_bar_style(tauri::TitleBarStyle::Overlay)
                .hidden_title(true)
                .traffic_light_position(tauri::LogicalPosition::new(20.0, 24.0));
            #[cfg_attr(not(target_os = "linux"), allow(unused_variables))]
            let window = builder.build()?;
            #[cfg(target_os = "linux")]
            window.with_webview(|webview| pinch_to_page(&webview.inner()))?;
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("failed to build the app");
    app.run(|app, event| {
        if let RunEvent::Exit = event {
            if let Some(mut child) = app.state::<Mutex<Option<Child>>>().lock().unwrap().take() {
                let _ = child.kill();
            }
        }
    });
}
