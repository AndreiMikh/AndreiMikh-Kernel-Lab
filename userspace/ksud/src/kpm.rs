/*
 * KPM (Kernel Patch Module) operations.
 *
 * Reached via the new single-extension ioctl KSU_IOCTL_EXTENSION with
 * extension_id=KSU_EXTENSION_KPM. The user payload is a struct ksu_kpm_cmd
 * forwarded verbatim to kernel/extension/kpm.c::do_kpm().
 */
use std::{
    collections::{BTreeSet, HashMap, HashSet},
    ffi::{CString, OsStr},
    fmt::Write as _,
    fs, io,
    os::unix::ffi::OsStrExt,
    os::unix::fs::PermissionsExt,
    path::{Path, PathBuf},
    sync::OnceLock,
    time::{SystemTime, UNIX_EPOCH},
};

use anyhow::{Context, Result, bail};
use serde::{Deserialize, Serialize};

use crate::defs::{KPM_CONFIG_DIR, KPM_DIR, KPM_MANIFEST, KPM_MAX_ARGS, KPM_MAX_CONFIG};
use crate::ksu_uapi;
use crate::ksucalls::kpm_io as kpm_ioctl;

const KPM_TEXT_BUF_SIZE: usize = 1024;
const KPM_INFO_BUF_SIZE: usize = 256;
const KPM_COMMAND_BUF_SIZE: usize = 8192;
const KPM_RUN_BUF_SIZE: usize = 8192;

const KPM_COMMAND_RECORD_SIZE: usize = 32 + 96 + 160;
const KPM_COMMAND_HEADER: &str = "KPM-COMMANDS v1";

/// Boot stage at which ksud loads a KPM module.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, Default, PartialEq, Eq, clap::ValueEnum)]
#[serde(rename_all = "kebab-case")]
pub enum KpmBootStage {
    #[default]
    #[value(name = "post-fs-data")]
    PostFsData,
    #[value(name = "service")]
    Service,
    #[value(name = "late-load")]
    LateLoad,
}

impl KpmBootStage {
    const fn as_str(self) -> &'static str {
        match self {
            Self::PostFsData => "post-fs-data",
            Self::Service => "service",
            Self::LateLoad => "late-load",
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct KpmEntry {
    pub id: String,
    #[serde(default)]
    pub file: String,
    #[serde(default = "default_enabled")]
    pub enabled: bool,
    #[serde(default)]
    pub boot_stage: KpmBootStage,
    #[serde(default)]
    pub args: String,
    #[serde(default = "default_order")]
    pub order: i32,
    #[serde(default)]
    pub installed_at: u64,
}

const fn default_enabled() -> bool {
    true
}

const fn default_order() -> i32 {
    100
}

#[derive(Serialize, Deserialize, Clone, Debug)]
struct KpmManifest {
    #[serde(default = "manifest_version")]
    version: u32,
    #[serde(default)]
    modules: Vec<KpmEntry>,
}

const fn manifest_version() -> u32 {
    1
}

impl Default for KpmManifest {
    fn default() -> Self {
        Self {
            version: manifest_version(),
            modules: Vec::new(),
        }
    }
}

#[derive(Clone, Debug)]
struct KpmMeta {
    name: String,
    version: String,
    author: String,
    description: String,
    has_ctl0: bool,
}

#[derive(Clone, Debug)]
struct InstalledModule {
    entry: KpmEntry,
    path: PathBuf,
    meta: KpmMeta,
}

static CONFIG_GID: OnceLock<Option<i32>> = OnceLock::new();

fn kpm_io(control_code: u32, arg1: u64, arg2: u64) -> Result<i32> {
    let mut ret = -1i32;
    let mut cmd = ksu_uapi::ksu_kpm_cmd {
        control_code: u64::from(control_code),
        arg1,
        arg2,
        result_code: &raw mut ret as u64,
    };
    let result = unsafe { kpm_ioctl(&raw mut cmd) }
        .with_context(|| format!("KPM ioctl {control_code} failed"))?;
    if result < 0 {
        bail!(
            "KPM ioctl {control_code} failed: {}",
            io::Error::from_raw_os_error(-result)
        );
    }
    Ok(ret)
}

fn check_result(operation: &str, ret: i32) -> Result<()> {
    if ret < 0 {
        // Keep the io::Error in the chain: callers such as reload() treat
        // -ENOENT from unload as "already unloaded".
        let error = anyhow::Error::new(io::Error::from_raw_os_error(-ret));
        return Err(error.context(operation.to_string()));
    }
    Ok(())
}

fn read_text(control_code: u32, capacity: usize, operation: &str) -> Result<String> {
    let mut buf = vec![0u8; capacity];
    let ret = kpm_io(control_code, buf.as_mut_ptr() as u64, buf.len() as u64)?;
    check_result(operation, ret)?;
    Ok(buf2str(&buf))
}

fn cstring(value: &OsStr, description: &str) -> Result<CString> {
    CString::new(value.as_bytes())
        .with_context(|| format!("{description} contains an embedded NUL byte"))
}

fn load_module_result<P>(path: P, args: Option<&str>, event: Option<&str>) -> Result<i32>
where
    P: AsRef<Path>,
{
    let path = path.as_ref();
    let path_c = cstring(path.as_os_str(), "KPM path")?;
    let args = args.map_or_else(|| CString::new(String::new()), CString::new)?;
    let event_c = event.map(CString::new).transpose()?;
    let event_cmd = event_c
        .as_ref()
        .map(|event_c| ksu_uapi::ksu_kpm_load_event_cmd {
            args: args.as_ptr() as u64,
            event: event_c.as_ptr() as u64,
        });
    let control_code = if event_cmd.is_some() {
        ksu_uapi::SUKISU_KPM_LOAD_EVENT
    } else {
        ksu_uapi::SUKISU_KPM_LOAD
    };
    let payload_ptr = event_cmd
        .as_ref()
        .map_or(args.as_ptr() as u64, |cmd| std::ptr::from_ref(cmd) as u64);

    kpm_io(control_code, path_c.as_ptr() as u64, payload_ptr)
}

pub fn load_module<P>(path: P, args: Option<&str>) -> Result<()>
where
    P: AsRef<Path>,
{
    let path = path.as_ref();
    let ret = load_module_result(path, args, None)?;
    check_result(
        &format!("Failed to load KPM module {}", path.display()),
        ret,
    )
}

fn load_module_at_event<P>(path: P, args: Option<&str>, event: &str) -> Result<()>
where
    P: AsRef<Path>,
{
    let path = path.as_ref();
    let mut ret = load_module_result(path, args, Some(event))?;
    if ret == -libc::EOPNOTSUPP {
        log::warn!(
            "KPM bridge does not support event-aware loading; falling back to the default load event"
        );
        ret = load_module_result(path, args, None)?;
    }
    check_result(
        &format!(
            "Failed to load KPM module {} at event {event}",
            path.display()
        ),
        ret,
    )
}

pub fn list(json: bool) -> Result<()> {
    if json {
        return list_json();
    }
    println!(
        "{}",
        read_text(
            ksu_uapi::SUKISU_KPM_LIST,
            KPM_TEXT_BUF_SIZE,
            "Failed to get KPM list",
        )?
    );
    Ok(())
}

pub fn unload_module(name: &str) -> Result<()> {
    let name_c = cstring(OsStr::new(name), "KPM module name")?;

    let ret = kpm_io(ksu_uapi::SUKISU_KPM_UNLOAD, name_c.as_ptr() as u64, 0)?;
    check_result(&format!("Failed to unload KPM module {name}"), ret)
}

pub fn info(name: &str) -> Result<()> {
    let name_c = cstring(OsStr::new(name), "KPM module name")?;
    let mut buf = vec![0u8; KPM_INFO_BUF_SIZE];

    let ret = kpm_io(
        ksu_uapi::SUKISU_KPM_INFO,
        name_c.as_ptr() as u64,
        buf.as_mut_ptr() as u64,
    )?;
    check_result(&format!("Failed to get KPM info for {name}"), ret)?;
    println!("{}", buf2str(&buf));
    Ok(())
}

pub fn control(name: &str, args: String) -> Result<i32> {
    let name_c = cstring(OsStr::new(name), "KPM module name")?;
    let args_c = CString::new(args)?;

    let ret = kpm_io(
        ksu_uapi::SUKISU_KPM_CONTROL,
        name_c.as_ptr() as u64,
        args_c.as_ptr() as u64,
    )?;
    check_result(&format!("Failed to control KPM module {name}"), ret)?;
    Ok(ret)
}

fn control_out(name: &str, args: &str) -> Result<(i32, String)> {
    let name_c = cstring(OsStr::new(name), "KPM module name")?;
    let args_c = CString::new(args)?;
    let mut output = vec![0u8; KPM_RUN_BUF_SIZE];
    let payload = ksu_uapi::ksu_kpm_control_out_cmd {
        args: args_c.as_ptr() as u64,
        out: output.as_mut_ptr() as u64,
        outlen: output.len() as u64,
    };
    let ret = kpm_io(
        ksu_uapi::SUKISU_KPM_CONTROL_OUT,
        name_c.as_ptr() as u64,
        std::ptr::from_ref(&payload) as u64,
    )?;
    Ok((ret, buf2str(&output)))
}

/// Run a ctl0 command and return its output without throwing away the module
/// return code. Old hosts that only know SUKISU_KPM_CONTROL fall back to it.
pub fn run(name: &str, args: String, json: bool) -> Result<()> {
    let (mut code, mut output) = control_out(name, &args)?;
    if code == -libc::EOPNOTSUPP {
        let name_c = cstring(OsStr::new(name), "KPM module name")?;
        let args_c = CString::new(args)?;
        code = kpm_io(
            ksu_uapi::SUKISU_KPM_CONTROL,
            name_c.as_ptr() as u64,
            args_c.as_ptr() as u64,
        )?;
        output.clear();
    }

    if json {
        println!("{}", serde_json::json!({ "code": code, "output": output }));
    } else {
        if !output.is_empty() {
            print!("{output}");
            if !output.ends_with('\n') {
                println!();
            }
        }
        println!("rc={code}");
    }
    Ok(())
}

/// Ask a module for its runtime help through ctl0("help").
pub fn help(name: &str) -> Result<()> {
    let (code, output) = control_out(name, "help")?;
    if output.is_empty() {
        bail!("KPM module {name} returned no help (rc={code})");
    }
    print!("{output}");
    if !output.ends_with('\n') {
        println!();
    }
    println!("rc={code}");
    Ok(())
}

fn u16_at(data: &[u8], off: usize) -> Option<u16> {
    Some(u16::from_le_bytes(data.get(off..off + 2)?.try_into().ok()?))
}

fn u32_at(data: &[u8], off: usize) -> Option<u32> {
    Some(u32::from_le_bytes(data.get(off..off + 4)?.try_into().ok()?))
}

fn u64_at(data: &[u8], off: usize) -> Option<u64> {
    Some(u64::from_le_bytes(data.get(off..off + 8)?.try_into().ok()?))
}

fn elf_section(data: &[u8], wanted: &str) -> Option<Vec<u8>> {
    if data.get(0..4)? != b"\x7fELF" || data.get(4) != Some(&2) {
        return None;
    }
    let shoff = u64_at(data, 0x28)? as usize;
    let shentsize = u16_at(data, 0x3a)? as usize;
    let shnum = u16_at(data, 0x3c)? as usize;
    let shstrndx = u16_at(data, 0x3e)? as usize;
    if shentsize < 64 || shnum == 0 || shstrndx >= shnum {
        return None;
    }
    let shstr_hdr = shoff.checked_add(shstrndx.checked_mul(shentsize)?)?;
    let shstr_off = u64_at(data, shstr_hdr + 24)? as usize;
    let shstr_size = u64_at(data, shstr_hdr + 32)? as usize;
    let shstr = data.get(shstr_off..shstr_off.checked_add(shstr_size)?)?;

    for i in 0..shnum {
        let hdr = shoff.checked_add(i.checked_mul(shentsize)?)?;
        let name_off = u32_at(data, hdr)? as usize;
        let name = shstr.get(name_off..)?.split(|&b| b == 0).next()?;
        if name != wanted.as_bytes() {
            continue;
        }
        let off = u64_at(data, hdr + 24)? as usize;
        let size = u64_at(data, hdr + 32)? as usize;
        return data.get(off..off.checked_add(size)?).map(<[u8]>::to_vec);
    }
    None
}

fn kpm_info_name(data: &[u8]) -> Option<String> {
    let info = elf_section(data, ".kpm.info")?;
    info.split(|&b| b == 0)
        .find_map(|entry| entry.strip_prefix(b"name="))
        .map(|name| String::from_utf8_lossy(name).into_owned())
}

fn find_kpm_file(name: &str) -> Option<std::path::PathBuf> {
    if name.is_empty() || name.contains('/') || name.contains('\\') {
        return None;
    }
    let direct = Path::new(KPM_DIR).join(format!("{name}.kpm"));
    if direct.is_file() {
        return Some(direct);
    }
    for entry in fs::read_dir(KPM_DIR).ok()?.flatten() {
        let path = entry.path();
        if path.extension() != Some(OsStr::new("kpm")) {
            continue;
        }
        if let Ok(data) = fs::read(&path)
            && kpm_info_name(&data).as_deref() == Some(name)
        {
            return Some(path);
        }
    }
    None
}

fn sanitize_command_field(bytes: &[u8]) -> String {
    let end = bytes.iter().position(|&b| b == 0).unwrap_or(bytes.len());
    bytes[..end]
        .iter()
        .map(|&b| {
            if b == b'\t' || b == b'\n' || b == b'\r' {
                b' '
            } else {
                b
            }
        })
        .collect::<Vec<u8>>()
        .into_iter()
        .map(char::from)
        .collect()
}

fn commands_from_file(name: &str) -> Result<String> {
    let path =
        find_kpm_file(name).ok_or_else(|| anyhow::anyhow!("KPM file for {name} not found"))?;
    let data = fs::read(&path).with_context(|| format!("read {}", path.display()))?;
    let section = elf_section(&data, ".kpm.commands").unwrap_or_default();
    let mut out = String::from(KPM_COMMAND_HEADER);
    out.push('\n');
    for record in section
        .as_chunks::<KPM_COMMAND_RECORD_SIZE>()
        .0
        .iter()
        .take(16)
    {
        let cmd = sanitize_command_field(&record[..32]);
        let usage = sanitize_command_field(&record[32..128]);
        let help = sanitize_command_field(&record[128..288]);
        if cmd.is_empty() {
            continue;
        }
        let _ = writeln!(out, "{cmd}\t{usage}\t{help}");
    }
    Ok(out)
}

/// List the commands declared by a module. Prefer the loaded host's table;
/// fall back to the installed .kpm file so older boot-image hosts still work.
pub fn commands(name: &str) -> Result<()> {
    let name_c = cstring(OsStr::new(name), "KPM module name")?;
    let mut buf = vec![0u8; KPM_COMMAND_BUF_SIZE];
    let ret = kpm_io(
        ksu_uapi::SUKISU_KPM_COMMANDS,
        name_c.as_ptr() as u64,
        buf.as_mut_ptr() as u64,
    )?;
    if ret >= 0 {
        let text = buf2str(&buf);
        if text.starts_with(KPM_COMMAND_HEADER) && text.lines().count() > 1 {
            print!("{text}");
            if !text.ends_with('\n') {
                println!();
            }
            return Ok(());
        }
    }

    if let Ok(text) = commands_from_file(name) {
        print!("{text}");
        if !text.ends_with('\n') {
            println!();
        }
        return Ok(());
    }

    if ret < 0 {
        bail!(
            "Failed to get KPM commands for {name}: {}",
            io::Error::from_raw_os_error(-ret)
        );
    }
    print!("{}", buf2str(&buf));
    Ok(())
}

pub fn num() -> Result<i32> {
    let ret = kpm_io(ksu_uapi::SUKISU_KPM_NUM, 0, 0)?;
    check_result("Failed to get KPM module count", ret)?;
    println!("{ret}");
    Ok(ret)
}

pub fn version() -> Result<()> {
    let version = read_text(
        ksu_uapi::SUKISU_KPM_VERSION,
        KPM_TEXT_BUF_SIZE,
        "Failed to get KPM version",
    )?;
    print!("{}", version.trim());
    Ok(())
}

/// Print which host currently serves the KPM ABI:
///
///   boot     kpimg embedded in the running boot image (KPM patch present)
///   module   a separately loaded kpm.ko (boot image has no KPM patch)
///   none     no KPM host is reachable
///   unknown  a host answered but is too old to report its identity
///
/// Older hosts (and a missing host) both reject the identity op, so a
/// negative reply falls back to VERSION to tell them apart. An ioctl-level
/// failure is propagated: the caller must treat it as "cannot determine".
fn host_name() -> Result<&'static str> {
    let host = kpm_io(ksu_uapi::SUKISU_KPM_HOST, 0, 0)?;

    let name = if host == ksu_uapi::SUKISU_KPM_HOST_BOOT_IMAGE as i32 {
        "boot"
    } else if host == ksu_uapi::SUKISU_KPM_HOST_MODULE as i32 {
        "module"
    } else if host < 0 {
        // Either no host is loaded, or the host predates this op. VERSION
        // still answers when a (possibly older) host is serving KPM.
        let mut buf = vec![0u8; KPM_TEXT_BUF_SIZE];
        let ret = kpm_io(
            ksu_uapi::SUKISU_KPM_VERSION,
            buf.as_mut_ptr() as u64,
            buf.len() as u64,
        )?;
        if ret >= 0 { "unknown" } else { "none" }
    } else {
        "unknown"
    };
    Ok(name)
}

pub fn host() -> Result<()> {
    println!("{}", host_name()?);
    Ok(())
}

pub fn check_version() -> Result<String> {
    let binding = read_text(
        ksu_uapi::SUKISU_KPM_VERSION,
        KPM_TEXT_BUF_SIZE,
        "KPM version ioctl failed",
    )?;
    let ver = binding.trim();
    if ver.is_empty() {
        bail!("KPM version response is empty");
    }
    log::info!("KPM: version check ok: {ver}");
    Ok(ver.to_string())
}

fn ensure_dir() -> Result<()> {
    let dir = Path::new(KPM_DIR);

    fs::create_dir_all(dir).with_context(|| format!("Failed to create {}", dir.display()))?;
    let metadata = fs::symlink_metadata(dir)
        .with_context(|| format!("Failed to inspect {}", dir.display()))?;
    if !metadata.is_dir() {
        bail!("KPM path {} is not a directory", dir.display());
    }

    if metadata.permissions().mode() & 0o7777 != 0o777 {
        fs::set_permissions(dir, fs::Permissions::from_mode(0o777))
            .with_context(|| format!("Failed to set permissions on {}", dir.display()))?;
    }

    Ok(())
}

fn ensure_config_dir() -> Result<()> {
    let dir = Path::new(KPM_CONFIG_DIR);
    fs::create_dir_all(dir).with_context(|| format!("create {}", dir.display()))?;
    fs::set_permissions(dir, fs::Permissions::from_mode(0o700))
        .with_context(|| format!("chmod {}", dir.display()))?;
    Ok(())
}

fn is_safe_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 32
        && id != "."
        && id != ".."
        && !id.contains('/')
        && !id.contains('\\')
        && !id.chars().any(char::is_control)
}

fn config_path(id: &str) -> Result<PathBuf> {
    if !is_safe_id(id) {
        bail!("unsafe KPM module id: {id}");
    }
    Ok(Path::new(KPM_CONFIG_DIR).join(format!("{id}.conf")))
}

fn read_manifest() -> Result<KpmManifest> {
    let text = match fs::read_to_string(KPM_MANIFEST) {
        Ok(text) => text,
        Err(error) if error.kind() == io::ErrorKind::NotFound => {
            return Ok(KpmManifest::default());
        }
        Err(error) => {
            return Err(error).with_context(|| format!("read {KPM_MANIFEST}"));
        }
    };
    if text.trim().is_empty() {
        return Ok(KpmManifest::default());
    }

    let mut manifest: KpmManifest = serde_json::from_str(&text).context("parse KPM manifest")?;
    manifest.version = manifest_version();
    let mut seen = HashSet::new();
    manifest.modules.retain_mut(|entry| {
        if !is_safe_id(&entry.id) {
            log::warn!("KPM: manifest has unsafe module id {:?}", entry.id);
            return false;
        }
        if entry.file.trim().is_empty() {
            entry.file = format!("{}.kpm", entry.id);
        }
        if !seen.insert(entry.id.clone()) {
            log::warn!("KPM: duplicate manifest entry {}", entry.id);
            return false;
        }
        true
    });
    Ok(manifest)
}

fn write_atomic(path: &Path, data: &[u8], mode: u32) -> Result<()> {
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir).with_context(|| format!("create {}", dir.display()))?;
    }
    let name = path
        .file_name()
        .and_then(OsStr::to_str)
        .ok_or_else(|| anyhow::anyhow!("invalid path {}", path.display()))?;
    let temp = path.with_file_name(format!(".{name}.tmp"));
    fs::write(&temp, data).with_context(|| format!("write {}", temp.display()))?;
    fs::set_permissions(&temp, fs::Permissions::from_mode(mode))
        .with_context(|| format!("chmod {}", temp.display()))?;
    fs::rename(&temp, path).with_context(|| format!("replace {}", path.display()))?;
    Ok(())
}

fn write_manifest(manifest: &KpmManifest) -> Result<()> {
    let data = serde_json::to_vec_pretty(manifest)?;
    write_atomic(Path::new(KPM_MANIFEST), &data, 0o600)
}

fn kpm_info_value(data: &[u8], key: &str) -> Option<String> {
    let info = elf_section(data, ".kpm.info")?;
    let prefix = format!("{key}=");
    info.split(|&b| b == 0)
        .find_map(|entry| entry.strip_prefix(prefix.as_bytes()))
        .map(|value| String::from_utf8_lossy(value).into_owned())
}

fn read_kpm_meta(path: &Path) -> Result<KpmMeta> {
    let data = fs::read(path).with_context(|| format!("read {}", path.display()))?;
    let fallback = path
        .file_stem()
        .and_then(OsStr::to_str)
        .unwrap_or_default()
        .to_string();
    Ok(KpmMeta {
        name: kpm_info_value(&data, "name")
            .filter(|name| !name.is_empty())
            .unwrap_or(fallback),
        version: kpm_info_value(&data, "version").unwrap_or_default(),
        author: kpm_info_value(&data, "author").unwrap_or_default(),
        description: kpm_info_value(&data, "description").unwrap_or_default(),
        has_ctl0: elf_section(&data, ".kpm.ctl0").is_some(),
    })
}

fn scan_installed() -> Result<Vec<InstalledModule>> {
    let dir = Path::new(KPM_DIR);
    if !dir.is_dir() {
        return Ok(Vec::new());
    }

    let mut modules = Vec::new();
    for entry in fs::read_dir(dir).with_context(|| format!("read {}", dir.display()))? {
        let entry = entry?;
        if !entry.file_type()?.is_file() {
            continue;
        }
        let path = entry.path();
        if path.extension() != Some(OsStr::new("kpm")) {
            continue;
        }
        let meta = match read_kpm_meta(&path) {
            Ok(meta) => meta,
            Err(error) => {
                log::warn!("KPM: cannot read {}: {error:#}", path.display());
                continue;
            }
        };
        if !is_safe_id(&meta.name) {
            log::warn!(
                "KPM: unsafe module name {:?} in {}",
                meta.name,
                path.display()
            );
            continue;
        }
        let file = path
            .file_name()
            .and_then(OsStr::to_str)
            .unwrap_or_default()
            .to_string();
        modules.push(InstalledModule {
            entry: KpmEntry {
                id: meta.name.clone(),
                file,
                enabled: true,
                boot_stage: KpmBootStage::PostFsData,
                args: String::new(),
                order: 1000,
                installed_at: 0,
            },
            path,
            meta,
        });
    }
    modules.sort_by(|a, b| a.entry.id.cmp(&b.entry.id));
    Ok(modules)
}

/// Merge the manifest with the installed `.kpm` files.  An unlisted file keeps
/// the legacy behaviour: enabled, post-fs-data, no args.
fn merged_modules() -> Result<Vec<InstalledModule>> {
    let manifest = read_manifest()?;
    let mut modules = scan_installed()?;
    let mut entries: HashMap<String, KpmEntry> = manifest
        .modules
        .into_iter()
        .map(|entry| (entry.id.clone(), entry))
        .collect();

    for module in &mut modules {
        if let Some(entry) = entries.remove(&module.entry.id) {
            module.entry = entry;
            module.entry.file = module
                .path
                .file_name()
                .and_then(OsStr::to_str)
                .unwrap_or_default()
                .to_string();
        }
    }
    for entry in entries.keys() {
        log::warn!("KPM: manifest entry {entry} has no installed .kpm file");
    }

    modules.sort_by(|a, b| {
        a.entry
            .order
            .cmp(&b.entry.order)
            .then_with(|| a.entry.id.cmp(&b.entry.id))
    });
    Ok(modules)
}

/// Before the first manifest mutation, snapshot every installed file so a new
/// manifest cannot hide modules that used to autostart.
fn snapshot_manifest() -> Result<KpmManifest> {
    let mut manifest = read_manifest()?;
    for module in scan_installed()? {
        if !manifest
            .modules
            .iter()
            .any(|entry| entry.id == module.entry.id)
        {
            manifest.modules.push(KpmEntry {
                id: module.entry.id,
                file: module.entry.file,
                enabled: true,
                boot_stage: KpmBootStage::PostFsData,
                args: String::new(),
                order: 1000,
                installed_at: 0,
            });
        }
    }
    Ok(manifest)
}

fn find_module(id: &str) -> Result<InstalledModule> {
    merged_modules()?
        .into_iter()
        .find(|module| module.entry.id == id)
        .ok_or_else(|| anyhow::anyhow!("KPM module {id} is not installed"))
}

fn loaded_names() -> HashSet<String> {
    read_text(
        ksu_uapi::SUKISU_KPM_LIST,
        KPM_TEXT_BUF_SIZE,
        "Failed to get KPM list",
    )
    .unwrap_or_default()
    .lines()
    .map(str::trim)
    .filter(|name| !name.is_empty())
    .map(str::to_string)
    .collect()
}

fn config_io(subop: u32, name: Option<&str>, data: Option<&[u8]>) -> Result<i32> {
    let name_c = name
        .map(|value| CString::new(value.as_bytes()))
        .transpose()?;
    let payload = ksu_uapi::ksu_kpm_config_cmd {
        subop,
        reserved: 0,
        name: name_c.as_ref().map_or(0, |name| name.as_ptr() as u64),
        data: data.map_or(0, |data| data.as_ptr() as u64),
        len: data.map_or(0, |data| data.len() as u64),
    };
    kpm_io(
        ksu_uapi::SUKISU_KPM_CONFIG,
        std::ptr::from_ref(&payload) as u64,
        0,
    )
}

fn config_gid() -> Option<i32> {
    *CONFIG_GID.get_or_init(
        || match config_io(ksu_uapi::SUKISU_KPM_CONFIG_GID, None, None) {
            Ok(gid) if gid >= 0 => Some(gid),
            Ok(ret) => {
                log::warn!("KPM: host does not expose the config store (rc={ret})");
                None
            }
            Err(error) => {
                log::warn!("KPM: config store probe failed: {error:#}");
                None
            }
        },
    )
}

fn config_set(id: &str, data: &[u8]) -> Result<i32> {
    if data.len() > KPM_MAX_CONFIG {
        bail!("KPM config is larger than {KPM_MAX_CONFIG} bytes");
    }
    let ret = config_io(ksu_uapi::SUKISU_KPM_CONFIG_SET, Some(id), Some(data))?;
    if ret <= 0 {
        bail!(
            "KPM config set failed: {}",
            io::Error::from_raw_os_error(-ret)
        );
    }
    Ok(ret)
}

fn config_clear(id: &str) -> Result<()> {
    let ret = config_io(ksu_uapi::SUKISU_KPM_CONFIG_CLEAR, Some(id), None)?;
    if ret < 0 && ret != -libc::ENOENT {
        bail!(
            "KPM config clear failed: {}",
            io::Error::from_raw_os_error(-ret)
        );
    }
    Ok(())
}

fn validate_args(args: &str) -> Result<()> {
    if args.len() > KPM_MAX_ARGS {
        bail!("KPM load args exceed {KPM_MAX_ARGS} bytes");
    }
    if args
        .split_whitespace()
        .any(|token| token.starts_with("cfg="))
    {
        bail!("KPM load args must not contain the reserved cfg= token");
    }
    Ok(())
}

fn with_cfg(args: &str, token: &str) -> Result<String> {
    let base = args.trim_end();
    let combined = if base.is_empty() {
        token.to_string()
    } else {
        format!("{base} {token}")
    };
    if combined.len() > KPM_MAX_ARGS {
        bail!("KPM load args exceed {KPM_MAX_ARGS} bytes");
    }
    Ok(combined)
}

fn read_config(id: &str) -> Result<Option<String>> {
    let path = config_path(id)?;
    let data = match fs::read(&path) {
        Ok(data) => data,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(error).with_context(|| format!("read {}", path.display())),
    };
    if data.len() > KPM_MAX_CONFIG {
        bail!(
            "KPM config {} is larger than {KPM_MAX_CONFIG} bytes",
            path.display()
        );
    }
    String::from_utf8(data)
        .with_context(|| format!("{} is not UTF-8", path.display()))
        .map(Some)
}

fn write_config(id: &str, text: &str) -> Result<()> {
    if text.len() > KPM_MAX_CONFIG {
        bail!("KPM config is larger than {KPM_MAX_CONFIG} bytes");
    }
    ensure_config_dir()?;
    write_atomic(&config_path(id)?, text.as_bytes(), 0o600)
}

fn clear_config(id: &str) -> Result<()> {
    let path = config_path(id)?;
    match fs::remove_file(&path) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| format!("remove {}", path.display())),
    }
}

fn restore_config(id: &str, text: Option<&str>) -> Result<()> {
    text.map_or_else(|| clear_config(id), |text| write_config(id, text))
}

fn is_errno(error: &anyhow::Error, errno: i32) -> bool {
    error.chain().any(|cause| {
        cause
            .downcast_ref::<io::Error>()
            .and_then(io::Error::raw_os_error)
            == Some(errno)
    })
}

fn load_entry(
    module: &InstalledModule,
    config: Option<&str>,
    event: &str,
    strict: bool,
) -> Result<()> {
    let mut args = module.entry.args.clone();
    if let Some(text) = config.filter(|text| !text.is_empty()) {
        if let Some(gid) = config_gid() {
            match config_set(&module.entry.id, text.as_bytes()) {
                Ok(did) => {
                    let token = format!("cfg={gid},{did},{}", text.len());
                    match with_cfg(&args, &token) {
                        Ok(combined) => args = combined,
                        Err(error) if strict => return Err(error),
                        Err(error) => log::warn!(
                            "KPM: {} config token not applied: {error:#}",
                            module.entry.id
                        ),
                    }
                }
                Err(error) if strict => return Err(error),
                Err(error) => log::warn!("KPM: {} config not applied: {error:#}", module.entry.id),
            }
        } else {
            log::warn!(
                "KPM: host cannot inject config; {} will use its fallback",
                module.entry.id
            );
        }
    }

    let args = if args.is_empty() {
        None
    } else {
        Some(args.as_str())
    };
    load_module_at_event(&module.path, args, event)
        .with_context(|| format!("load KPM module {}", module.entry.id))
}

fn apply_config_text(id: &str, text: &str, apply: bool) -> Result<()> {
    if text.len() > KPM_MAX_CONFIG {
        bail!("KPM config is larger than {KPM_MAX_CONFIG} bytes");
    }
    let module = find_module(id)?;
    let old = read_config(id)?;
    if old.as_deref() == Some(text) {
        return Ok(());
    }
    let was_loaded = loaded_names().contains(id);

    if apply && was_loaded {
        match unload_module(id) {
            Ok(()) => {}
            Err(error) if is_errno(&error, libc::ENOENT) => {}
            Err(error) => return Err(error).context("unload before applying KPM config"),
        }
    }

    if let Err(error) = write_config(id, text) {
        if apply && was_loaded {
            let _ = load_entry(&module, old.as_deref(), "reload", false);
        }
        return Err(error);
    }
    if !apply {
        return Ok(());
    }

    match load_entry(&module, Some(text), "reload", true) {
        Ok(()) => Ok(()),
        Err(error) => {
            let _ = restore_config(id, old.as_deref());
            if was_loaded {
                let _ = load_entry(&module, old.as_deref(), "reload", false);
            }
            Err(error).context("apply KPM config failed; previous config restored")
        }
    }
}

pub fn booted_load() -> Result<()> {
    boot_load_stage(KpmBootStage::PostFsData)
}

/// Records the module name the host actually registered, so later boots can
/// tell whether it is loaded without assuming a name.  The name inside the ELF
/// is unrelated to the file name, and implementations disagree on it.
const HOST_NAME_FILE: &str = "host.name";

/// Module names the host actually registered at a previous load.
fn recorded_host_name() -> Option<String> {
    let text = fs::read_to_string(Path::new(KPM_DIR).join(HOST_NAME_FILE)).ok()?;
    let name = text.trim();
    if name.is_empty() || !Path::new("/sys/module").join(name).exists() {
        return None;
    }
    Some(name.to_owned())
}

/// Every module currently registered in /sys/module.
fn loaded_module_names() -> BTreeSet<String> {
    fs::read_dir("/sys/module").map_or_default(|entries| {
        entries
            .flatten()
            .filter_map(|entry| entry.file_name().into_string().ok())
            .collect()
    })
}

/// Whether a KPM host answers right now, whatever its module is called.
fn host_answers() -> bool {
    read_text(ksu_uapi::SUKISU_KPM_VERSION, KPM_TEXT_BUF_SIZE, "probe").is_ok()
}

/// Load the standalone host (`kpm-<kmi>.ko`, or `kpm-custom.ko` on kernels
/// without a GKI KMI) before any userspace `.kpm` module. The file is the
/// persistence marker written by the manager; there is no post-fs-data.d
/// shell hook.
fn load_host_module() -> Result<()> {
    if let Some(name) = recorded_host_name() {
        log::info!("KPM: host module {name} is already loaded");
        return Ok(());
    }

    // GKI names the persisted host after its KMI; kernels without a GKI KMI
    // (vendor 4.x/5.4 trees) stage the same file as `kpm-custom.ko`. Try the
    // KMI name first so a bundled module still wins when both exist.
    let kmi = crate::boot_patch::get_current_kmi().ok();
    let mut candidates = Vec::new();
    if let Some(kmi) = kmi.as_deref() {
        candidates.push(Path::new(KPM_DIR).join(format!("kpm-{kmi}.ko")));
    }
    candidates.push(Path::new(KPM_DIR).join("kpm-custom.ko"));
    let Some(path) = candidates.into_iter().find(|path| path.is_file()) else {
        log::debug!("KPM: no host kpm.ko at {}", Path::new(KPM_DIR).display());
        return Ok(());
    };

    log::info!("KPM: loading host kpm.ko {}", path.display());
    #[cfg(target_os = "android")]
    let before = loaded_module_names();
    #[cfg(target_os = "android")]
    if let Err(error) = crate::debug::load_module(&path, &[]) {
        // A host loaded by an older build left no name record, so this insmod
        // fails with EEXIST; a host that answers KPM means it is already there.
        if host_answers() {
            log::info!("KPM: a host already answers KPM; its module name is unknown");
            return Ok(());
        }
        return Err(error)
            .with_context(|| format!("KPM: failed to insmod host kpm.ko {}", path.display()));
    }
    #[cfg(not(target_os = "android"))]
    bail!("KPM: host kpm.ko loading is only supported on Android");

    #[cfg(target_os = "android")]
    {
        // `load_module` returning Ok means init_module returned 0, so the kernel
        // did register the module.  The name lives in the ELF, not in the file
        // name, so record whatever appeared instead of requiring a name.
        let appeared: Vec<String> = loaded_module_names().difference(&before).cloned().collect();
        match appeared.as_slice() {
            [] => log::warn!(
                "KPM: {} loaded, but /sys/module shows no new entry",
                path.display()
            ),
            [name] => {
                let record = Path::new(KPM_DIR).join(HOST_NAME_FILE);
                fs::write(&record, name).with_context(|| {
                    format!("KPM: cannot record the host name at {}", record.display())
                })?;
                log::info!("KPM: host module {name} loaded");
            }
            names => {
                log::warn!(
                    "KPM: several modules appeared while loading {}: {names:?}",
                    path.display()
                );
                let record = Path::new(KPM_DIR).join(HOST_NAME_FILE);
                fs::write(&record, &names[0]).with_context(|| {
                    format!("KPM: cannot record the host name at {}", record.display())
                })?;
                log::info!("KPM: host module {} loaded", names[0]);
            }
        }
    }
    Ok(())
}

/// Load enabled modules whose manifest stage matches [stage].  Missing
/// manifest entries fall back to the legacy full-directory scan.
pub fn boot_load_stage(stage: KpmBootStage) -> Result<()> {
    if crate::utils::is_safe_mode() {
        log::warn!("KPM: safe-mode - skipping {stage:?} modules");
        return Ok(());
    }

    ensure_dir()?;
    load_host_module()?;
    check_version()?;

    let loaded = loaded_names();
    let modules = match merged_modules() {
        Ok(modules) => modules,
        Err(error) => {
            log::warn!(
                "KPM: cannot read the manifest ({error:#}); falling back to the installed files"
            );
            scan_installed()?
        }
    };
    let mut failures = Vec::new();
    for module in modules {
        if !module.entry.enabled || module.entry.boot_stage != stage {
            continue;
        }
        if loaded.contains(&module.entry.id) {
            log::info!(
                "KPM: {} is already loaded; skipping {} stage",
                module.entry.id,
                stage.as_str()
            );
            continue;
        }
        let config = read_config(&module.entry.id).unwrap_or_else(|error| {
            log::warn!("KPM: cannot read config for {}: {error:#}", module.entry.id);
            None
        });
        if let Err(error) = load_entry(&module, config.as_deref(), stage.as_str(), false) {
            log::error!(
                "KPM: failed to load {} at {}: {error:#}",
                module.entry.id,
                stage.as_str()
            );
            failures.push(format!("{}: {error}", module.entry.id));
        }
    }
    if !failures.is_empty() {
        log::warn!(
            "KPM: {} module(s) failed at {}: {}",
            failures.len(),
            stage.as_str(),
            failures.join("; ")
        );
    }
    Ok(())
}

fn list_json() -> Result<()> {
    let loaded = loaded_names();
    let modules = merged_modules()?;
    let config_supported = config_gid().is_some();
    let host = host_name().unwrap_or_else(|error| {
        log::warn!("KPM: cannot determine host: {error:#}");
        "unknown"
    });
    let installed: HashSet<String> = modules
        .iter()
        .map(|module| module.entry.id.clone())
        .collect();

    let mut values = Vec::with_capacity(modules.len() + loaded.len());
    for module in modules {
        let cfg = config_path(&module.entry.id).ok();
        let has_config = cfg.as_ref().is_some_and(|path| path.is_file());
        let config_size = cfg
            .as_ref()
            .and_then(|path| fs::metadata(path).ok())
            .map_or(0, |metadata| metadata.len());
        values.push(serde_json::json!({
            "id": &module.entry.id,
            "name": &module.meta.name,
            "file": module.path.to_string_lossy(),
            "loaded": loaded.contains(&module.entry.id),
            "installed": true,
            "enabled": module.entry.enabled,
            "hasAction": module.meta.has_ctl0,
            "bootStage": module.entry.boot_stage.as_str(),
            "args": &module.entry.args,
            "order": module.entry.order,
            "hasConfig": has_config,
            "configSize": config_size,
            "version": &module.meta.version,
            "author": &module.meta.author,
            "description": &module.meta.description,
        }));
    }

    // A module loaded from an arbitrary path (the manager's test load, a manual
    // `kpm load`) has no manifest entry; still report it so the UI does not
    // pretend nothing is loaded.
    for name in loaded
        .iter()
        .filter(|name| !installed.contains(name.as_str()))
    {
        values.push(serde_json::json!({
            "id": name,
            "name": name,
            "file": "",
            "loaded": true,
            "installed": false,
            "enabled": false,
            "hasAction": true,
            "bootStage": "post-fs-data",
            "args": "",
            "order": 1000,
            "hasConfig": false,
            "configSize": 0,
            "version": "",
            "author": "",
            "description": "",
        }));
    }

    let output = serde_json::json!({
        "configSupported": config_supported,
        "host": host,
        "modules": values,
    });
    println!("{}", serde_json::to_string(&output)?);
    Ok(())
}

pub fn install(
    path: &Path,
    id: Option<&str>,
    stage: Option<KpmBootStage>,
    args: Option<String>,
    config: Option<&Path>,
    load: bool,
) -> Result<()> {
    let data = fs::read(path).with_context(|| format!("read {}", path.display()))?;
    if data.len() > 32 * 1024 * 1024 {
        bail!("KPM file is larger than 32 MiB");
    }
    let meta_name = kpm_info_name(&data)
        .ok_or_else(|| anyhow::anyhow!("not a KPM file: missing .kpm.info name"))?;
    if !is_safe_id(&meta_name) {
        bail!("unsafe KPM module name: {meta_name}");
    }
    let id = id.unwrap_or(meta_name.as_str());
    if id != meta_name {
        bail!("--id must match .kpm.info name ({meta_name})");
    }
    let args = args.unwrap_or_default();
    validate_args(&args)?;
    let config_text = config
        .map(|path| fs::read_to_string(path).with_context(|| format!("read {}", path.display())))
        .transpose()?;
    if let Some(text) = config_text.as_ref()
        && text.len() > KPM_MAX_CONFIG
    {
        bail!("KPM config is larger than {KPM_MAX_CONFIG} bytes");
    }

    ensure_dir()?;
    let mut manifest = snapshot_manifest()?;
    let target = Path::new(KPM_DIR).join(format!("{id}.kpm"));
    write_atomic(&target, &data, 0o600)?;

    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |duration| duration.as_secs());
    if let Some(entry) = manifest.modules.iter_mut().find(|entry| entry.id == id) {
        entry.file = format!("{id}.kpm");
        entry.enabled = true;
        if let Some(stage) = stage {
            entry.boot_stage = stage;
        }
        if !args.is_empty() {
            entry.args = args;
        }
        entry.installed_at = now;
    } else {
        manifest.modules.push(KpmEntry {
            id: id.to_string(),
            file: format!("{id}.kpm"),
            enabled: true,
            boot_stage: stage.unwrap_or_default(),
            args,
            order: 100,
            installed_at: now,
        });
    }

    if let Some(text) = config_text {
        write_config(id, &text)?;
    }
    write_manifest(&manifest)?;

    if load {
        reload(id)?;
    }
    Ok(())
}

pub fn uninstall(id: &str) -> Result<()> {
    if !is_safe_id(id) {
        bail!("unsafe KPM module id: {id}");
    }
    let path = merged_modules()
        .ok()
        .and_then(|modules| {
            modules
                .into_iter()
                .find(|module| module.entry.id == id)
                .map(|module| module.path)
        })
        .unwrap_or_else(|| Path::new(KPM_DIR).join(format!("{id}.kpm")));

    match unload_module(id) {
        Ok(()) => {}
        Err(error) if is_errno(&error, libc::ENOENT) => {}
        Err(error) => log::warn!("KPM: unload {id} before removal failed: {error:#}"),
    }
    match config_clear(id) {
        Ok(()) => {}
        Err(error) => log::warn!("KPM: clear kernel config for {id} failed: {error:#}"),
    }
    match fs::remove_file(&path) {
        Ok(()) => {}
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(error).with_context(|| format!("remove {}", path.display())),
    }
    clear_config(id)?;

    if let Ok(mut manifest) = read_manifest() {
        let before = manifest.modules.len();
        manifest.modules.retain(|entry| entry.id != id);
        if manifest.modules.len() != before {
            write_manifest(&manifest)?;
        }
    }
    Ok(())
}

pub fn set(
    id: &str,
    enabled: Option<bool>,
    stage: Option<KpmBootStage>,
    args: Option<String>,
    order: Option<i32>,
) -> Result<()> {
    if !is_safe_id(id) {
        bail!("unsafe KPM module id: {id}");
    }
    if let Some(args) = args.as_ref() {
        validate_args(args)?;
    }

    let mut manifest = snapshot_manifest()?;
    let entry = manifest
        .modules
        .iter_mut()
        .find(|entry| entry.id == id)
        .ok_or_else(|| anyhow::anyhow!("KPM module {id} is not installed"))?;
    if let Some(enabled) = enabled {
        entry.enabled = enabled;
    }
    if let Some(stage) = stage {
        entry.boot_stage = stage;
    }
    if let Some(args) = args {
        entry.args = args;
    }
    if let Some(order) = order {
        entry.order = order;
    }
    write_manifest(&manifest)
}

pub fn reload(id: &str) -> Result<()> {
    let module = find_module(id)?;
    let config = read_config(id)?;
    match unload_module(id) {
        Ok(()) => {}
        Err(error) if is_errno(&error, libc::ENOENT) => {}
        Err(error) => return Err(error).context("unload before reloading KPM module"),
    }
    load_entry(&module, config.as_deref(), "reload", true)
}

pub fn config_get(id: &str, json: bool) -> Result<()> {
    let path = config_path(id)?;
    let text = match fs::read_to_string(&path) {
        Ok(text) => Some(text),
        Err(error) if error.kind() == io::ErrorKind::NotFound => None,
        Err(error) => return Err(error).with_context(|| format!("read {}", path.display())),
    };
    if let Some(text) = text.as_ref()
        && text.len() > KPM_MAX_CONFIG
    {
        bail!(
            "KPM config {} is larger than {KPM_MAX_CONFIG} bytes",
            path.display()
        );
    }
    if json {
        let exists = text.is_some();
        let size = text.as_ref().map_or(0, String::len);
        let value = serde_json::json!({
            "exists": exists,
            "size": size,
            "content": text,
        });
        println!("{}", serde_json::to_string(&value)?);
    } else if let Some(text) = text {
        print!("{text}");
        if !text.ends_with('\n') {
            println!();
        }
    }
    Ok(())
}

pub fn config_set_file(id: &str, file: &Path, apply: bool) -> Result<()> {
    let text = fs::read_to_string(file).with_context(|| format!("read {}", file.display()))?;
    apply_config_text(id, &text, apply)
}

pub fn config_capture(id: &str, apply: bool) -> Result<()> {
    let (code, output) = control_out(id, "dump")?;
    if code < 0 && output.trim().is_empty() {
        bail!("KPM module {id} does not provide dump (rc={code})");
    }
    if apply {
        log::info!(
            "KPM: capture only snapshots the running config; use `kpm config set --apply` to reload"
        );
    }
    // The dump already describes the running module, so a reload would change
    // nothing and only risk an unload/load cycle.
    apply_config_text(id, &output, false)
}

pub fn config_clear_cmd(id: &str) -> Result<()> {
    if !is_safe_id(id) {
        bail!("unsafe KPM module id: {id}");
    }
    let _ = config_clear(id);
    clear_config(id)
}

/// Convert zero-padded kernel buffer to owned String.
/// DON'T REMOVE!!! we must use this method, because kernel use \0 to end of buffer
/// if directly to_string_lossy, we will get a lot of uninit data
/// refer: res = copy_to_user(arg1, &buffer, len + 1);
fn buf2str(buf: &[u8]) -> String {
    // Bound the scan even if an older kernel returns an unterminated buffer.
    let end = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
    String::from_utf8_lossy(&buf[..end]).into_owned()
}
