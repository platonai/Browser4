//! Browser4 Windows tray launcher — minimal runnable prototype.
//!
//! The goal is one double-click: the launcher boots the Browser4 backend, opens
//! the agent web console in the default browser, and then stays in the
//! notification area so the backend can be reached (and restarted) without a
//! terminal window ever appearing.
//!
//! Backend boot is deliberately **not** reimplemented here. It is
//! [`browser4_cli::daemon::ensure_server_running`] — the same call every CLI
//! command makes — so development-mode port allocation, the Windows WMI spawn
//! escape for tree-killing hosts, and the runtime-bundle download all behave
//! exactly as they do from the CLI. Duplicating any of that here is how this
//! project has broken Windows backend startup before.

#![cfg_attr(windows, windows_subsystem = "windows")]

#[cfg(not(windows))]
fn main() {
    eprintln!("browser4-launcher is Windows-only (notification-area prototype)");
    std::process::exit(1);
}

#[cfg(windows)]
fn main() {
    launcher::run();
}

#[cfg(windows)]
mod launcher {
    use std::fs::OpenOptions;
    use std::io::Write;
    use std::path::PathBuf;
    use std::ptr;
    use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU8, Ordering};
    use std::sync::{Arc, Mutex};
    use std::time::{SystemTime, UNIX_EPOCH};

    use browser4_cli::daemon;
    use tray_icon::menu::{Menu, MenuEvent, MenuEventHandler, MenuItem, PredefinedMenuItem};
    use tray_icon::{Icon, TrayIcon, TrayIconBuilder, TrayIconEvent};
    use windows_sys::Win32::System::Threading::GetCurrentThreadId;
    use windows_sys::Win32::UI::Shell::ShellExecuteW;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        DispatchMessageW, GetMessageW, MessageBoxW, PostThreadMessageW, TranslateMessage, MB_ICONERROR,
        MB_OK, MSG, SW_SHOWNORMAL, WM_APP,
    };

    // ---------------------------------------------------------------------
    // Backend status shared between the UI thread and the boot worker
    // ---------------------------------------------------------------------

    const ST_STARTING: u8 = 0;
    const ST_READY: u8 = 1;
    const ST_FAILED: u8 = 2;

    /// Wake the UI thread so it re-reads [`STATUS`] and repaints the tray icon.
    /// Posted as a thread message (no window handle), which is what a
    /// `windows_subsystem = "windows"` binary can use without owning a window.
    const WM_LAUNCHER_STATUS: u32 = WM_APP + 1;
    /// Leave the message loop and drop the tray icon.
    const WM_LAUNCHER_QUIT: u32 = WM_APP + 2;

    static UI_THREAD_ID: AtomicU32 = AtomicU32::new(0);
    static STATUS: AtomicU8 = AtomicU8::new(ST_STARTING);
    static WORKER_RUNNING: AtomicBool = AtomicBool::new(false);
    static BASE_URL: Mutex<Option<String>> = Mutex::new(None);
    static LAST_ERROR: Mutex<Option<String>> = Mutex::new(None);

    const ICON_SIZE: u32 = 32;

    // ---------------------------------------------------------------------
    // Entry point
    // ---------------------------------------------------------------------

    pub fn run() {
        // SAFETY: a plain getter with no preconditions.
        unsafe { UI_THREAD_ID.store(GetCurrentThreadId(), Ordering::SeqCst) };
        log_line("launcher starting");

        let menu = Menu::new();
        let open_item = MenuItem::new("打开 Web 控制台", true, None);
        let status_item = MenuItem::new("状态：正在启动后端…", false, None);
        let retry_item = MenuItem::new("重新启动后端", true, None);
        let separator = PredefinedMenuItem::separator();
        let quit_item = MenuItem::new("退出（后端继续在后台运行）", true, None);
        if let Err(error) = menu.append_items(&[
            &open_item,
            &status_item,
            &retry_item,
            &separator,
            &quit_item,
        ]) {
            fatal(&format!("无法创建托盘菜单：{error}"));
        }

        let tray = match TrayIconBuilder::new()
            .with_icon(status_icon(ST_STARTING))
            .with_tooltip("Browser4 · 正在启动后端…")
            .with_menu(Box::new(menu))
            // Left click must NOT open the menu: a double-click is how the
            // console is reopened, and the menu would swallow it.
            .with_menu_on_left_click(false)
            .build()
        {
            Ok(tray) => tray,
            Err(error) => fatal(&format!("无法创建托盘图标：{error}")),
        };

        install_event_handlers(&open_item, &retry_item, &quit_item);
        start_backend(true);
        pump_messages(&tray, &status_item);

        // Dropping the icon removes it from the notification area; the backend
        // itself stays up, because it was spawned detached by the CLI library.
        drop(tray);
        log_line("launcher exiting");
    }

    // ---------------------------------------------------------------------
    // Tray wiring
    // ---------------------------------------------------------------------

    /// Menu and tray handlers must be `Send + Sync` and outlive this frame, so
    /// they capture cloned [`MenuId`](tray_icon::menu::MenuId)s rather than the
    /// `!Send` items themselves.
    fn install_event_handlers(open_item: &MenuItem, retry_item: &MenuItem, quit_item: &MenuItem) {
        let open_id = open_item.id().clone();
        let retry_id = retry_item.id().clone();
        let quit_id = quit_item.id().clone();

        let handler: MenuEventHandler = Arc::new(move |event: MenuEvent| {
            if event.id == open_id {
                open_console();
            } else if event.id == retry_id {
                log_line("menu: restart backend");
                start_backend(true);
            } else if event.id == quit_id {
                log_line("menu: quit");
                request_quit();
            }
        });
        MenuEvent::set_event_handler(Some(handler));

        TrayIconEvent::set_event_handler(Some(|event: TrayIconEvent| {
            if matches!(event, TrayIconEvent::DoubleClick { .. }) {
                open_console();
            }
        }));
    }

    /// The Win32 message loop `tray-icon` requires on Windows: it dispatches the
    /// icon's own window messages and lets us handle our two thread messages
    /// inline, so every UI touch stays on this thread (the tray icon and menu
    /// items are not `Send`).
    fn pump_messages(tray: &TrayIcon, status_item: &MenuItem) {
        // SAFETY: `MSG` is a plain C struct; zeroing it is the documented
        // initialisation before `GetMessageW` writes into it.
        let mut message: MSG = unsafe { std::mem::zeroed() };
        loop {
            // SAFETY: valid out-pointer and a null hwnd filter (all windows of
            // this thread, plus messages posted to the thread itself).
            let result = unsafe { GetMessageW(&mut message, ptr::null_mut(), 0, 0) };
            if result == 0 || result == -1 {
                break;
            }
            if message.message == WM_LAUNCHER_QUIT {
                break;
            }
            if message.message == WM_LAUNCHER_STATUS {
                refresh_tray(tray, status_item);
                continue;
            }
            // SAFETY: `message` was filled in by `GetMessageW`.
            unsafe {
                TranslateMessage(&message);
                DispatchMessageW(&message);
            }
        }
    }

    fn refresh_tray(tray: &TrayIcon, status_item: &MenuItem) {
        let status = STATUS.load(Ordering::SeqCst);
        let base_url = BASE_URL.lock().unwrap().clone().unwrap_or_default();

        let (tooltip, label) = match status {
            ST_READY => (
                format!("Browser4 后端已就绪 · {base_url}"),
                format!("状态：已就绪 · {base_url}"),
            ),
            ST_FAILED => (
                "Browser4 后端启动失败".to_string(),
                "状态：启动失败（详见 launcher.log）".to_string(),
            ),
            _ => (
                "Browser4 · 正在启动后端…".to_string(),
                "状态：正在启动后端…".to_string(),
            ),
        };

        let _ = tray.set_icon(Some(status_icon(status)));
        let _ = tray.set_tooltip(Some(&tooltip));
        status_item.set_text(&label);
        log_line(&format!("status={status} tooltip={tooltip}"));

        if status == ST_FAILED {
            if let Some(error) = LAST_ERROR.lock().unwrap().clone() {
                log_line(&format!("backend error: {error}"));
                show_error(&format!("后端启动失败：\n\n{error}"));
            }
        }
    }

    // ---------------------------------------------------------------------
    // Backend boot (delegated to the CLI library)
    // ---------------------------------------------------------------------

    fn start_backend(open_on_ready: bool) {
        if WORKER_RUNNING.swap(true, Ordering::SeqCst) {
            log_line("backend worker already running, ignoring restart request");
            return;
        }
        STATUS.store(ST_STARTING, Ordering::SeqCst);
        post_to_ui(WM_LAUNCHER_STATUS);

        std::thread::spawn(move || {
            let base_url = daemon::resolve_base_url(None, None);
            log_line(&format!("backend base url: {base_url}"));
            *BASE_URL.lock().unwrap() = Some(base_url.clone());

            let result = match tokio::runtime::Builder::new_multi_thread()
                .enable_all()
                .build()
            {
                Ok(runtime) => runtime.block_on(daemon::ensure_server_running(&base_url, false)),
                Err(error) => Err(format!("无法创建 tokio 运行时：{error}")),
            };

            match result {
                Ok(()) => {
                    *LAST_ERROR.lock().unwrap() = None;
                    STATUS.store(ST_READY, Ordering::SeqCst);
                    log_line("backend ready");
                }
                Err(error) => {
                    *LAST_ERROR.lock().unwrap() = Some(error.clone());
                    STATUS.store(ST_FAILED, Ordering::SeqCst);
                    log_line(&format!("backend failed: {error}"));
                }
            }

            WORKER_RUNNING.store(false, Ordering::SeqCst);
            post_to_ui(WM_LAUNCHER_STATUS);

            if open_on_ready && STATUS.load(Ordering::SeqCst) == ST_READY {
                open_console();
            }
        });
    }

    // ---------------------------------------------------------------------
    // Shell integration
    // ---------------------------------------------------------------------

    /// Open `{base_url}/agent.html` in the user's default browser.
    ///
    /// `ShellExecuteW` is used instead of `cmd /C start` so no console window is
    /// created and URL quoting never becomes a shell-parsing problem.
    fn open_console() {
        let base_url = BASE_URL.lock().unwrap().clone();
        let Some(base_url) = base_url else {
            log_line("open console: backend address not resolved yet");
            return;
        };
        let url = format!("{}/agent.html", base_url.trim_end_matches('/'));

        // `agent.html` ships inside the runtime bundle, so a bundle older than
        // the page answers 404. Opening that tab silently leaves the user on a
        // blank page with no hint that the backend needs upgrading.
        match console_available(&base_url) {
            Ok(true) => {}
            Ok(false) => {
                log_line(&format!("backend {base_url} does not serve /agent.html"));
                show_error(&format!(
                    "后端 {base_url} 没有提供 /agent.html。\n\n\
                     这通常意味着已安装的运行时包版本较旧。请运行：\n  browser4-cli upgrade\n\n\
                     然后从托盘菜单选择「重新启动后端」。"
                ));
                return;
            }
            // A failed probe is not proof the page is missing (the backend may
            // be mid-restart); open it rather than blocking a working console.
            Err(error) => log_line(&format!("console probe failed: {error} (opening anyway)")),
        }

        log_line(&format!("opening {url}"));

        let operation: Vec<u16> = "open".encode_utf16().chain(Some(0)).collect();
        let target: Vec<u16> = url.encode_utf16().chain(Some(0)).collect();
        // SAFETY: both strings are null-terminated UTF-16 buffers that outlive
        // the call, and the handle/parameter arguments are documented as
        // optional (null is accepted).
        unsafe {
            ShellExecuteW(
                ptr::null_mut(),
                operation.as_ptr(),
                target.as_ptr(),
                ptr::null(),
                ptr::null(),
                SW_SHOWNORMAL,
            );
        }
    }

    fn request_quit() {
        post_to_ui(WM_LAUNCHER_QUIT);
    }

    /// Is the agent web console actually served by this backend?
    ///
    /// Proxies are bypassed on purpose: probing a loopback address must not be
    /// routed through `HTTPS_PROXY`, which would both stall and lie.
    fn console_available(base_url: &str) -> Result<bool, String> {
        let url = format!("{}/agent.html", base_url.trim_end_matches('/'));
        let client = reqwest::blocking::Client::builder()
            // Short: this runs on the UI thread when the menu opens the console,
            // and a loopback backend either answers in milliseconds or not at all.
            .timeout(std::time::Duration::from_secs(3))
            .no_proxy()
            .build()
            .map_err(|error| error.to_string())?;
        let response = client.get(&url).send().map_err(|error| error.to_string())?;
        Ok(response.status().is_success())
    }

    fn post_to_ui(message: u32) {
        let thread_id = UI_THREAD_ID.load(Ordering::SeqCst);
        if thread_id != 0 {
            // SAFETY: posting to a live thread id; a stale id only fails the call.
            unsafe { PostThreadMessageW(thread_id, message, 0, 0) };
        }
    }

    // ---------------------------------------------------------------------
    // Icon + diagnostics
    // ---------------------------------------------------------------------

    /// An anti-aliased filled circle in the status colour. Generated in code so
    /// the prototype ships no binary asset.
    fn status_icon(status: u8) -> Icon {
        let (red, green, blue) = match status {
            ST_READY => (0x3f, 0xb9, 0x50),
            ST_FAILED => (0xf8, 0x51, 0x49),
            _ => (0xd2, 0x99, 0x22),
        };

        let size = ICON_SIZE as f32;
        let centre = (size - 1.0) / 2.0;
        let radius = size / 2.0 - 1.0;

        let mut rgba = Vec::with_capacity((ICON_SIZE * ICON_SIZE * 4) as usize);
        for y in 0..ICON_SIZE {
            for x in 0..ICON_SIZE {
                let dx = x as f32 - centre;
                let dy = y as f32 - centre;
                let distance = (dx * dx + dy * dy).sqrt();
                let alpha = if distance <= radius - 0.5 {
                    255.0
                } else if distance >= radius + 0.5 {
                    0.0
                } else {
                    (radius + 0.5 - distance) * 255.0
                };
                rgba.extend_from_slice(&[red, green, blue, alpha as u8]);
            }
        }

        Icon::from_rgba(rgba, ICON_SIZE, ICON_SIZE).expect("generated icon is 32x32 RGBA")
    }

    /// `windows_subsystem = "windows"` has no console, so diagnostics go to a
    /// file — a silently dead launcher is not debuggable.
    fn log_line(text: &str) {
        let Some(path) = log_path() else { return };
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        if let Ok(mut file) = OpenOptions::new().create(true).append(true).open(&path) {
            let _ = writeln!(file, "[{}] {text}", elapsed_secs());
        }
    }

    fn log_path() -> Option<PathBuf> {
        let root = std::env::var_os("LOCALAPPDATA")?;
        Some(PathBuf::from(root).join("Browser4").join("launcher.log"))
    }

    fn elapsed_secs() -> u64 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|since| since.as_secs())
            .unwrap_or(0)
    }

    fn show_error(message: &str) {
        let text: Vec<u16> = message.encode_utf16().chain(Some(0)).collect();
        let caption: Vec<u16> = "Browser4 Launcher".encode_utf16().chain(Some(0)).collect();
        // SAFETY: null owner window is valid, both strings are null-terminated.
        unsafe {
            MessageBoxW(
                ptr::null_mut(),
                text.as_ptr(),
                caption.as_ptr(),
                MB_OK | MB_ICONERROR,
            );
        }
    }

    fn fatal(message: &str) -> ! {
        log_line(&format!("fatal: {message}"));
        show_error(message);
        std::process::exit(1);
    }
}
