// A window on the graph page, with the graph server running for as long as the window is open.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::net::TcpStream;
use std::path::Path;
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

/// Starts the server from this repo, through a login shell so nix is on PATH as in a terminal.
/// Leaves one that is already running alone, and only ever stops the one it started.
fn start_server() -> Option<Child> {
    if listening() {
        return None;
    }
    let repo = Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap();
    let shell = std::env::var("SHELL").unwrap_or_else(|_| "/bin/sh".into());
    let log = std::fs::File::options().create(true).append(true).open(repo.join("server.log")).ok()?;
    Command::new(shell)
        .args(["-lc", "exec nix run ."])
        .current_dir(repo)
        .stdout(log.try_clone().ok()?)
        .stderr(log)
        .spawn()
        .ok()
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

fn main() {
    let mut server = start_server();
    wait_for(&mut server);
    let app = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .manage(Mutex::new(server))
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
            let page = Url::parse(&format!("http://127.0.0.1:{PORT}/"))?;
            // Links to Linear, GitHub and Todoist open in the browser, not in this window.
            let browser = |url: &Url| {
                let _ = tauri_plugin_opener::open_url(url.as_str(), None::<&str>);
            };
            WebviewWindowBuilder::new(app, "main", WebviewUrl::External(page))
                .title("Project Graph")
                .inner_size(1100.0, 900.0)
                .on_navigation(move |url| is_page(url) || { browser(url); false })
                .on_new_window(move |url, _| {
                    browser(&url);
                    NewWindowResponse::Deny
                })
                .build()?;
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
