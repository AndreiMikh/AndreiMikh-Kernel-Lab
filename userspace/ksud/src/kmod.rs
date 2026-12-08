//! Loose kernel module management (`ksud kmod`).
//!
//! The manager copies a `.ko` file into `/data/adb/kmods` through ksud; ksud
//! then owns the manifest, dependency-ordered loading, unloading and boot-time
//! loading. `ksud kmod list` is the single source of state for the manager UI.

use anyhow::{Context, Result, bail};
use log::{info, warn};
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::Write;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::process::Command;

pub const KMOD_DIR: &str = "/data/adb/kmods";
const MANIFEST_FILE: &str = "manifest.json";
const MANIFEST_VERSION: u32 = 1;
const MAX_KO_BYTES: u64 = 32 * 1024 * 1024;
const MAX_LOG_BYTES: u64 = 64 * 1024;
const LOG_TAIL_BYTES: usize = 32 * 1024;
const LOG_TAIL_LINES: usize = 8;
const MODULE_BLACKLIST_PATH: &str = "/sys/module/kernel/parameters/module_blacklist";
const KSU_BLOCK_MODULES_PATH: &str = "/sys/module/kernelsu/parameters/block_modules";
const CMDLINE_PATH: &str = "/proc/cmdline";
const MODULES_DEP_DIRS: [&str; 6] = [
    "/lib/modules",
    "/vendor/lib/modules",
    "/vendor_dlkm/lib/modules",
    "/system/lib/modules",
    "/system_dlkm/lib/modules",
    "/odm/lib/modules",
];

/// How a module is handed to the kernel.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, Default, PartialEq, Eq, clap::ValueEnum)]
#[serde(rename_all = "lowercase")]
pub enum LoadMethod {
    #[default]
    Ksud,
    System,
    Custom,
}

impl LoadMethod {
    const fn as_str(self) -> &'static str {
        match self {
            Self::Ksud => "ksud",
            Self::System => "system",
            Self::Custom => "custom",
        }
    }
}

/// Boot stage at which ksud tries to load the module.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, Default, PartialEq, Eq, clap::ValueEnum)]
#[serde(rename_all = "kebab-case")]
pub enum BootStage {
    #[default]
    Off,
    PostFsData,
    Service,
}

/// Where the active kernel module blacklist was read from.
#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
enum BlockedSource {
    Sysfs,
    Cmdline,
    None,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct KmodEntry {
    pub name: String,
    #[serde(default)]
    pub file: String,
    #[serde(default)]
    pub vermagic: String,
    #[serde(default)]
    pub depends: Vec<String>,
    #[serde(default)]
    pub softdep: Vec<String>,
    #[serde(default)]
    pub method: LoadMethod,
    #[serde(default)]
    pub command: String,
    #[serde(default)]
    pub params: String,
    #[serde(default)]
    pub boot_stage: BootStage,
    #[serde(default)]
    pub installed_at: u64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
struct KmodManifest {
    #[serde(default = "manifest_version")]
    version: u32,
    #[serde(default)]
    modules: Vec<KmodEntry>,
}

const fn manifest_version() -> u32 {
    MANIFEST_VERSION
}

impl Default for KmodManifest {
    fn default() -> Self {
        Self {
            version: MANIFEST_VERSION,
            modules: Vec::new(),
        }
    }
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
struct LoadedModule {
    name: String,
    size: u64,
    ref_count: u32,
    used_by: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CommandOutcome {
    ok: bool,
    message: Option<String>,
    reboot_required: bool,
}

impl CommandOutcome {
    const fn success() -> Self {
        Self {
            ok: true,
            message: None,
            reboot_required: false,
        }
    }

    const fn failure(message: String, reboot_required: bool) -> Self {
        Self {
            ok: false,
            message: Some(message),
            reboot_required,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ListModule {
    entry: KmodEntry,
    size: u64,
    modified_at: u64,
    loaded: bool,
    file_present: bool,
    log: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ListResponse {
    storage: String,
    kernel_release: String,
    manifest_readable: bool,
    modules: Vec<ListModule>,
    loaded: Vec<LoadedModule>,
    blocked: Vec<String>,
    blocked_source: BlockedSource,
    /// Subset of `blocked` that came from SukiSU's own `block_modules=`.
    blocked_by_sukisu: Vec<String>,
    modules_dep: String,
    dependency_dir: Option<String>,
    dependency_available: bool,
}

/// Options passed from the CLI to [install].
pub struct InstallOptions<'a> {
    pub name: Option<&'a str>,
    pub method: LoadMethod,
    pub command: &'a str,
    pub params: &'a str,
    pub boot_stage: BootStage,
    pub load_now: bool,
}

/// Options passed from the CLI to [update].
pub struct UpdateOptions<'a> {
    pub method: Option<LoadMethod>,
    pub command: Option<&'a str>,
    pub params: Option<&'a str>,
    pub boot_stage: Option<BootStage>,
    pub reload: bool,
}

fn kmod_dir() -> PathBuf {
    PathBuf::from(KMOD_DIR)
}

fn manifest_path() -> PathBuf {
    kmod_dir().join(MANIFEST_FILE)
}

fn module_file(name: &str) -> String {
    format!("{name}.ko")
}

fn module_path(name: &str) -> PathBuf {
    kmod_dir().join(module_file(name))
}

fn log_path(name: &str) -> PathBuf {
    kmod_dir().join(format!("{name}.boot.log"))
}

fn is_safe_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 64
        && name
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
}

fn canonical_name(raw: &str) -> Option<String> {
    let trimmed = raw.trim().trim_matches(|ch| ch == '"' || ch == '\'');
    if trimmed.is_empty() || trimmed == "(null)" || trimmed.starts_with('#') {
        return None;
    }
    let base = trimmed.rsplit('/').next().unwrap_or(trimmed);
    let base = base.strip_suffix(".ko").unwrap_or(base);
    let base = base.replace('-', "_");
    is_safe_name(&base).then_some(base)
}

fn canonical_dep_list(raw: &[String]) -> Vec<String> {
    let mut result = Vec::new();
    for item in raw {
        if let Some(name) = canonical_name(item)
            && !result.contains(&name)
        {
            result.push(name);
        }
    }
    result
}

fn normalize_entry(mut entry: KmodEntry) -> Option<KmodEntry> {
    let name = canonical_name(&entry.name)?;
    entry.name = name;
    entry.file = module_file(&entry.name);
    entry.depends = canonical_dep_list(&entry.depends);
    entry.softdep = canonical_dep_list(&entry.softdep);
    entry.params = entry.params.trim().to_owned();
    entry.command = entry.command.trim().to_owned();
    Some(entry)
}

fn name_from_file(path: &Path) -> String {
    let raw = path
        .file_name()
        .map_or_else(String::default, |name| name.to_string_lossy().into_owned());
    let stem = raw.split_once('.').map_or(raw.as_str(), |(stem, _)| stem);
    let normalized: String = stem
        .chars()
        .map(|ch| {
            if ch.is_ascii_alphanumeric() || ch == '_' {
                ch
            } else {
                '_'
            }
        })
        .collect();
    let trimmed = normalized.trim_matches('_');
    let capped = trimmed.get(..64).unwrap_or(trimmed);
    if capped.is_empty() {
        "module".to_owned()
    } else {
        capped.to_owned()
    }
}

fn read_manifest_text() -> Result<Option<String>> {
    let path = manifest_path();
    match fs::read_to_string(&path) {
        Ok(text) => Ok(Some(text)),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(error).with_context(|| format!("read {}", path.display())),
    }
}

fn parse_manifest(text: &str) -> Result<KmodManifest> {
    if text.trim().is_empty() {
        return Ok(KmodManifest::default());
    }
    let mut manifest: KmodManifest =
        serde_json::from_str(text).context("parse kernel module manifest")?;
    manifest.version = MANIFEST_VERSION;
    manifest.modules = manifest
        .modules
        .into_iter()
        .filter_map(normalize_entry)
        .collect();
    let mut seen = std::collections::HashSet::new();
    manifest
        .modules
        .retain(|entry| seen.insert(entry.name.clone()));
    Ok(manifest)
}

fn read_manifest() -> Result<KmodManifest> {
    read_manifest_text()?.map_or_else(|| Ok(KmodManifest::default()), |text| parse_manifest(&text))
}

fn write_manifest(manifest: &KmodManifest) -> Result<()> {
    let dir = kmod_dir();
    fs::create_dir_all(&dir).with_context(|| format!("create {}", dir.display()))?;
    let temp = dir.join(".manifest.json.tmp");
    let data = serde_json::to_vec_pretty(manifest)?;
    fs::write(&temp, data).with_context(|| format!("write {}", temp.display()))?;
    fs::set_permissions(&temp, fs::Permissions::from_mode(0o600))?;
    fs::rename(&temp, manifest_path()).context("replace kernel module manifest")?;
    Ok(())
}

fn parse_loaded_modules(text: &str) -> Vec<LoadedModule> {
    let mut result = Vec::new();
    for line in text.lines() {
        let fields: Vec<&str> = line.split_whitespace().collect();
        if fields.len() < 4 {
            continue;
        }
        let Some(name) = canonical_name(fields[0]) else {
            continue;
        };
        let used_by = if fields[3] == "-" {
            Vec::new()
        } else {
            fields[3].split(',').filter_map(canonical_name).collect()
        };
        result.push(LoadedModule {
            name,
            size: fields[1].parse().unwrap_or(0),
            ref_count: fields[2].parse().unwrap_or(0),
            used_by,
        });
    }
    result
}

fn read_loaded_modules() -> Vec<LoadedModule> {
    fs::read_to_string("/proc/modules")
        .map_or_else(|_| Vec::new(), |text| parse_loaded_modules(&text))
}

fn module_loaded(name: &str) -> bool {
    read_loaded_modules()
        .iter()
        .any(|module| module.name == name)
}

fn parse_blocked_names(raw: &str) -> Vec<String> {
    let mut names = Vec::new();
    for item in raw.split(|ch: char| ch == ',' || ch.is_whitespace()) {
        if let Some(name) = canonical_name(item)
            && !names.contains(&name)
        {
            names.push(name);
        }
    }
    names
}

fn blocked_from_cmdline(cmdline: &str) -> Vec<String> {
    let mut names = Vec::new();
    for token in cmdline.split_whitespace() {
        let Some(value) = token
            .strip_prefix("module_blacklist=")
            .or_else(|| token.strip_prefix("block_modules="))
        else {
            continue;
        };
        for name in parse_blocked_names(value) {
            if !names.contains(&name) {
                names.push(name);
            }
        }
    }
    names
}

fn read_blocked_modules() -> (Vec<String>, BlockedSource) {
    if let Ok(raw) = fs::read_to_string(MODULE_BLACKLIST_PATH) {
        return (parse_blocked_names(&raw), BlockedSource::Sysfs);
    }
    fs::read_to_string(CMDLINE_PATH).map_or_else(
        |_| (Vec::new(), BlockedSource::None),
        |cmdline| {
            let names = blocked_from_cmdline(&cmdline);
            let source = if names.is_empty() {
                BlockedSource::None
            } else {
                BlockedSource::Cmdline
            };
            (names, source)
        },
    )
}

/// The `block_modules=` list SukiSU itself was configured with. The kernel
/// keeps its parsed copy in a root-readable module parameter; kernels that
/// predate it simply have no file, so nothing gets marked.
fn read_sukisu_block_modules() -> Vec<String> {
    fs::read_to_string(KSU_BLOCK_MODULES_PATH)
        .map_or_else(|_| Vec::new(), |raw| parse_blocked_names(&raw))
}

/// Keep only configured names that made it into the effective blacklist; a
/// truncated or skipped `block_modules=` entry must not be presented as
/// blocked by SukiSU.
fn sukisu_blocked_subset(configured: Vec<String>, blocked: &[String]) -> Vec<String> {
    configured
        .into_iter()
        .filter(|name| blocked.contains(name))
        .collect()
}

fn find_modules_dep() -> Option<PathBuf> {
    MODULES_DEP_DIRS
        .iter()
        .map(|dir| Path::new(dir).join("modules.dep"))
        .find(|path| path.is_file())
}

fn read_text_or_empty(path: &Path) -> String {
    fs::read_to_string(path).unwrap_or_default()
}

fn read_kernel_release() -> String {
    fs::read_to_string("/proc/sys/kernel/osrelease")
        .map_or_else(|_| String::new(), |release| release.trim().to_owned())
}

fn read_log_tail(name: &str) -> String {
    let Ok(text) = fs::read_to_string(log_path(name)) else {
        return String::new();
    };
    let lines: Vec<&str> = text.lines().collect();
    let start = lines.len().saturating_sub(LOG_TAIL_LINES);
    lines[start..].join("\n")
}

fn append_log(name: &str, message: &str) {
    let path = log_path(name);
    if let Ok(metadata) = fs::metadata(&path)
        && metadata.len() > MAX_LOG_BYTES
        && let Ok(data) = fs::read(&path)
    {
        let start = data.len().saturating_sub(LOG_TAIL_BYTES);
        let _ = fs::write(&path, &data[start..]);
    }
    if let Ok(mut file) = fs::OpenOptions::new().create(true).append(true).open(&path) {
        let _ = writeln!(
            file,
            "[{}] {message}",
            chrono::Local::now().format("%Y-%m-%d %H:%M:%S")
        );
    }
}

fn find_entry<'a>(manifest: &'a KmodManifest, name: &str) -> Option<&'a KmodEntry> {
    manifest.modules.iter().find(|entry| entry.name == name)
}

/// Post-order DFS over managed dependencies whose files are present. The
/// returned list places dependencies before the module and drops cycles.
fn load_order(manifest: &KmodManifest, target: &str) -> Vec<String> {
    let mut order = Vec::new();
    let mut visited = std::collections::HashSet::new();
    visit_load_order(manifest, target, &mut visited, &mut order);
    order
}

fn visit_load_order(
    manifest: &KmodManifest,
    name: &str,
    visited: &mut std::collections::HashSet<String>,
    order: &mut Vec<String>,
) {
    if !visited.insert(name.to_owned()) {
        return;
    }
    if let Some(entry) = find_entry(manifest, name) {
        for dependency in entry.depends.iter().chain(entry.softdep.iter()) {
            if find_entry(manifest, dependency).is_some() && module_path(dependency).is_file() {
                visit_load_order(manifest, dependency, visited, order);
            }
        }
    }
    if module_path(name).is_file() {
        order.push(name.to_owned());
    }
}

fn boot_order(manifest: &KmodManifest, stage: BootStage) -> Vec<String> {
    let mut order = Vec::new();
    let mut visited = std::collections::HashSet::new();
    for entry in &manifest.modules {
        if entry.boot_stage == stage {
            visit_load_order(manifest, &entry.name, &mut visited, &mut order);
        }
    }
    order
}

fn shell_quote(value: &str) -> String {
    let escaped = value.replace('\'', "'\\''");
    format!("'{escaped}'")
}

fn custom_command(entry: &KmodEntry, path: &Path, params: &[String]) -> Result<String> {
    let template = entry.command.trim();
    if template.is_empty() {
        bail!("custom load command is empty");
    }
    let quoted_path = shell_quote(&path.to_string_lossy());
    let quoted_params = params
        .iter()
        .map(|param| shell_quote(param))
        .collect::<Vec<_>>()
        .join(" ");
    let has_path = template.contains("%s");
    let has_params = template.contains("%a");
    let mut command = template
        .replace("%s", &quoted_path)
        .replace("%a", &quoted_params);
    if !has_path {
        command.push(' ');
        command.push_str(&quoted_path);
    }
    if !has_params && !quoted_params.is_empty() {
        command.push(' ');
        command.push_str(&quoted_params);
    }
    Ok(command)
}

fn load_entry(entry: &KmodEntry) -> Result<()> {
    let path = module_path(&entry.name);
    if !path.is_file() {
        bail!("{} is missing", path.display());
    }
    let params: Vec<String> = entry.params.split_whitespace().map(str::to_owned).collect();
    match entry.method {
        LoadMethod::Ksud => crate::debug::load_module(&path, &params)
            .with_context(|| format!("ksud insmod {}", path.display()))?,
        LoadMethod::System => {
            let status = Command::new("/system/bin/insmod")
                .arg(&path)
                .args(&params)
                .status()
                .context("run /system/bin/insmod")?;
            if !status.success() {
                bail!("/system/bin/insmod failed with {status}");
            }
        }
        LoadMethod::Custom => {
            let command = custom_command(entry, &path, &params)?;
            let status = Command::new("/system/bin/sh")
                .arg("-c")
                .arg(&command)
                .status()
                .context("run custom load command")?;
            if !status.success() {
                bail!("custom load command failed with {status}");
            }
        }
    }
    if !module_loaded(&entry.name) {
        bail!(
            "{} is not present in /proc/modules after loading",
            entry.name
        );
    }
    Ok(())
}

fn unload_loaded(name: &str) -> Result<()> {
    if !module_loaded(name) {
        return Ok(());
    }
    let cname = std::ffi::CString::new(name).context("module name contains a NUL byte")?;
    rustix::system::delete_module(&cname, 0).with_context(|| format!("delete_module {name}"))?;
    if module_loaded(name) {
        bail!("{name} is still loaded");
    }
    Ok(())
}

fn load_managed(name: &str) -> Result<()> {
    let manifest = read_manifest()?;
    if find_entry(&manifest, name).is_none() {
        bail!("{name} is not managed");
    }
    if !module_path(name).is_file() {
        bail!("{} is missing", module_path(name).display());
    }
    for module_name in load_order(&manifest, name) {
        if module_loaded(&module_name) {
            continue;
        }
        let Some(entry) = find_entry(&manifest, &module_name) else {
            continue;
        };
        load_entry(entry).with_context(|| format!("load {module_name}"))?;
    }
    Ok(())
}

fn print_outcome(outcome: &CommandOutcome) -> Result<()> {
    println!("{}", serde_json::to_string(outcome)?);
    Ok(())
}

fn removal_order(manifest: &KmodManifest, target: &str) -> Vec<String> {
    let mut nodes = Vec::new();
    let mut seen = std::collections::HashSet::new();
    seen.insert(target.to_owned());
    nodes.push(target.to_owned());
    let mut queue = vec![target.to_owned()];
    while let Some(current) = queue.pop() {
        for entry in &manifest.modules {
            let depends_on_current = entry
                .depends
                .iter()
                .chain(entry.softdep.iter())
                .any(|dependency| dependency == &current);
            if depends_on_current && seen.insert(entry.name.clone()) {
                nodes.push(entry.name.clone());
                queue.push(entry.name.clone());
            }
        }
    }
    let mut visited = std::collections::HashSet::new();
    let mut order = Vec::new();
    for node in &nodes {
        visit_removal_order(manifest, node, &seen, &mut visited, &mut order);
    }
    order.reverse();
    order
}

fn visit_removal_order(
    manifest: &KmodManifest,
    name: &str,
    nodes: &std::collections::HashSet<String>,
    visited: &mut std::collections::HashSet<String>,
    order: &mut Vec<String>,
) {
    if !visited.insert(name.to_owned()) {
        return;
    }
    if let Some(entry) = find_entry(manifest, name) {
        for dependency in entry.depends.iter().chain(entry.softdep.iter()) {
            if nodes.contains(dependency) {
                visit_removal_order(manifest, dependency, nodes, visited, order);
            }
        }
    }
    order.push(name.to_owned());
}

/// `ksud kmod list`: JSON state for the manager.
///
/// # Errors
/// Returns an error when the manifest cannot be read or the JSON serialization fails.
pub fn list() -> Result<()> {
    let (manifest, manifest_readable) = read_manifest_text()?.map_or_else(
        || (KmodManifest::default(), true),
        |text| match parse_manifest(&text) {
            Ok(manifest) => (manifest, true),
            Err(error) => {
                warn!("kmod: {error:#}");
                (KmodManifest::default(), false)
            }
        },
    );
    let loaded = read_loaded_modules();
    let (blocked, blocked_source) = read_blocked_modules();
    let blocked_by_sukisu = sukisu_blocked_subset(read_sukisu_block_modules(), &blocked);
    let dep_path = find_modules_dep();
    let modules_dep = dep_path
        .as_deref()
        .map_or_else(String::new, read_text_or_empty);
    let dependency_dir = dep_path
        .as_deref()
        .and_then(Path::parent)
        .map(|dir| dir.display().to_string());
    let modules = manifest
        .modules
        .iter()
        .map(|entry| {
            let path = module_path(&entry.name);
            let metadata = fs::metadata(&path).ok();
            let size = metadata.as_ref().map_or(0, fs::Metadata::len);
            let modified_at = metadata
                .as_ref()
                .and_then(|meta| meta.modified().ok())
                .and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok())
                .map_or(0, |duration| duration.as_secs());
            ListModule {
                entry: entry.clone(),
                size,
                modified_at,
                loaded: loaded.iter().any(|module| module.name == entry.name),
                file_present: metadata.is_some(),
                log: read_log_tail(&entry.name),
            }
        })
        .collect();
    let response = ListResponse {
        storage: KMOD_DIR.to_owned(),
        kernel_release: read_kernel_release(),
        manifest_readable,
        modules,
        loaded,
        blocked,
        blocked_source,
        blocked_by_sukisu,
        modules_dep,
        dependency_dir,
        dependency_available: dep_path.is_some(),
    };
    println!("{}", serde_json::to_string(&response)?);
    Ok(())
}

/// `ksud kmod install`: copy a `.ko` into the managed directory, record it and
/// optionally load it.
///
/// # Errors
/// Returns an error when the file is not a usable kernel module, the name is
/// unsafe, the manifest cannot be written, or an immediate load fails.
pub fn install(source: &Path, options: &InstallOptions<'_>) -> Result<()> {
    let metadata = fs::metadata(source).with_context(|| format!("stat {}", source.display()))?;
    if !metadata.is_file() {
        bail!("{} is not a file", source.display());
    }
    if metadata.len() > MAX_KO_BYTES {
        bail!("{} is larger than 32 MB", source.display());
    }
    let modinfo = probe_modinfo(source)?;
    let name = if let Some(raw) = options.name {
        canonical_name(raw).with_context(|| format!("invalid module name: {raw}"))?
    } else {
        modinfo
            .name
            .as_deref()
            .and_then(canonical_name)
            .unwrap_or_else(|| name_from_file(source))
    };
    if !is_safe_name(&name) {
        bail!("invalid module name: {name}");
    }
    let dir = kmod_dir();
    fs::create_dir_all(&dir).with_context(|| format!("create {}", dir.display()))?;
    let temp = dir.join(format!(".{name}.ko.tmp"));
    let destination = module_path(&name);
    fs::copy(source, &temp).with_context(|| format!("copy {}", source.display()))?;
    fs::set_permissions(&temp, fs::Permissions::from_mode(0o600))?;
    fs::rename(&temp, &destination)
        .with_context(|| format!("replace {}", destination.display()))?;

    let file = module_file(&name);
    let entry = KmodEntry {
        name,
        file,
        vermagic: modinfo.vermagic,
        depends: modinfo.depends,
        softdep: modinfo.softdep,
        method: options.method,
        command: options.command.trim().to_owned(),
        params: options.params.trim().to_owned(),
        boot_stage: options.boot_stage,
        installed_at: std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |duration| duration.as_secs()),
    };
    let mut manifest = read_manifest()?;
    manifest.modules.retain(|item| item.name != entry.name);
    manifest.modules.push(entry.clone());
    write_manifest(&manifest)?;
    if options.load_now {
        load_managed(&entry.name)?;
    }
    print_outcome(&CommandOutcome::success())
}

/// `ksud kmod update`: change load settings without touching the .ko file.
///
/// # Errors
/// Returns an error when the module is not managed or the manifest cannot be written.
pub fn update(name: &str, options: &UpdateOptions<'_>) -> Result<()> {
    let name = canonical_name(name).context("invalid module name")?;
    let mut manifest = read_manifest()?;
    let Some(entry) = manifest.modules.iter_mut().find(|entry| entry.name == name) else {
        bail!("{name} is not managed");
    };
    if let Some(method) = options.method {
        entry.method = method;
    }
    if let Some(command) = options.command {
        command.trim().clone_into(&mut entry.command);
    }
    if let Some(params) = options.params {
        params.trim().clone_into(&mut entry.params);
    }
    if let Some(stage) = options.boot_stage {
        entry.boot_stage = stage;
    }
    write_manifest(&manifest)?;
    if options.reload {
        if let Err(error) = unload_loaded(&name) {
            return print_outcome(&CommandOutcome::failure(format!("{error:#}"), false));
        }
        if let Err(error) = load_managed(&name) {
            return print_outcome(&CommandOutcome::failure(format!("{error:#}"), false));
        }
    }
    print_outcome(&CommandOutcome::success())
}

/// `ksud kmod load`: load a managed module, dependencies first.
///
/// # Errors
/// Returns an error when the module or one of its dependencies cannot be loaded.
pub fn load(name: &str) -> Result<()> {
    let name = canonical_name(name).context("invalid module name")?;
    load_managed(&name)?;
    print_outcome(&CommandOutcome::success())
}

/// `ksud kmod unload`: rmmod a module without deleting any files.
///
/// # Errors
/// Returns an error when the module name is invalid or the outcome cannot be printed.
pub fn unload(name: &str) -> Result<()> {
    let name = canonical_name(name).context("invalid module name")?;
    if let Err(error) = unload_loaded(&name) {
        let users = read_loaded_modules()
            .into_iter()
            .find(|module| module.name == name)
            .map_or_else(String::new, |module| module.used_by.join(", "));
        let message = if users.is_empty() {
            format!("{error:#}")
        } else {
            users
        };
        return print_outcome(&CommandOutcome::failure(message, false));
    }
    print_outcome(&CommandOutcome::success())
}

/// `ksud kmod remove`: unload dependents first, delete the file and manifest entry.
///
/// # Errors
/// Returns an error when the module is not managed or the manifest cannot be written.
pub fn remove(name: &str) -> Result<()> {
    let name = canonical_name(name).context("invalid module name")?;
    let mut manifest = read_manifest()?;
    if find_entry(&manifest, &name).is_none() {
        bail!("{name} is not managed");
    }
    let order = removal_order(&manifest, &name);
    let mut unload_errors = Vec::new();
    for module_name in &order {
        if module_loaded(module_name)
            && let Err(error) = unload_loaded(module_name)
        {
            unload_errors.push(format!("{module_name}: {error:#}"));
        }
    }
    let _ = fs::remove_file(module_path(&name));
    let _ = fs::remove_file(log_path(&name));
    manifest.modules.retain(|entry| entry.name != name);
    write_manifest(&manifest)?;
    if let Some(still_loaded) = read_loaded_modules()
        .into_iter()
        .find(|module| module.name == name)
    {
        let users = if still_loaded.used_by.is_empty() {
            name.clone()
        } else {
            still_loaded.used_by.join(", ")
        };
        return print_outcome(&CommandOutcome::failure(users, true));
    }
    if unload_errors.is_empty() {
        print_outcome(&CommandOutcome::success())
    } else {
        print_outcome(&CommandOutcome::failure(unload_errors.join("; "), false))
    }
}

/// Load modules whose `bootStage` matches [stage]. Called by ksud's own boot
/// stages, replacing post-fs-data.d/service.d shell scripts.
pub fn boot_load(stage: BootStage) {
    if stage == BootStage::Off {
        return;
    }
    if crate::utils::is_safe_mode() {
        warn!("kmod: safe mode, skip boot load");
        return;
    }
    let manifest = match read_manifest() {
        Ok(manifest) => manifest,
        Err(error) => {
            warn!("kmod: cannot read the manifest for boot load: {error:#}");
            return;
        }
    };
    for name in boot_order(&manifest, stage) {
        let Some(entry) = find_entry(&manifest, &name) else {
            continue;
        };
        if module_loaded(&name) {
            continue;
        }
        match load_entry(entry) {
            Ok(()) => {
                append_log(
                    &name,
                    &format!("loaded at boot ({})", entry.method.as_str()),
                );
                info!("kmod: loaded {name} at boot");
            }
            Err(error) => {
                append_log(&name, &format!("boot load failed: {error:#}"));
                warn!("kmod: boot load {name} failed: {error:#}");
            }
        }
    }
}

/// Minimal `.modinfo` reader for a relocatable ELF64 module.
struct ModInfo {
    name: Option<String>,
    vermagic: String,
    depends: Vec<String>,
    softdep: Vec<String>,
}

fn probe_modinfo(path: &Path) -> Result<ModInfo> {
    let data = fs::read(path).with_context(|| format!("read {}", path.display()))?;
    if data.len() < 0x40 || &data[0..4] != b"\x7fELF" {
        bail!("{} is not an ELF file", path.display());
    }
    if data[4] != 2 || data[5] != 1 {
        bail!("{} is not a 64-bit little-endian ELF", path.display());
    }
    let elf_type = u16::from_le_bytes([data[16], data[17]]);
    if elf_type != 1 {
        bail!("{} is not a relocatable kernel module", path.display());
    }
    let machine = u16::from_le_bytes([data[18], data[19]]);
    if machine != 0xB7 && machine != 0x3E {
        bail!("{} is neither arm64 nor x86-64", path.display());
    }
    let section_table_offset =
        usize::try_from(read_u64(&data, 0x28)?).context("section table offset is too large")?;
    let section_entry_size = read_u16(&data, 0x3A)? as usize;
    let section_count = read_u16(&data, 0x3C)? as usize;
    let section_names_index = read_u16(&data, 0x3E)? as usize;
    let section_table_size = section_entry_size
        .checked_mul(section_count)
        .context("section table is too large")?;
    let section_table_end = section_table_offset
        .checked_add(section_table_size)
        .context("section table is too large")?;
    if section_entry_size < 64
        || section_count == 0
        || section_names_index >= section_count
        || section_table_end > data.len()
    {
        bail!("{} has a malformed section table", path.display());
    }
    let names_header = section_header(
        &data,
        section_table_offset,
        section_entry_size,
        section_names_index,
    )?;
    let names_offset = usize::try_from(read_u64(&data, names_header + 24)?)
        .context("section name table offset is too large")?;
    let names_size = usize::try_from(read_u64(&data, names_header + 32)?)
        .context("section name table size is too large")?;
    let names = data
        .get(names_offset..names_offset.saturating_add(names_size))
        .context("section name table is out of bounds")?;
    for index in 0..section_count {
        let header = section_header(&data, section_table_offset, section_entry_size, index)?;
        let name_offset = read_u32(&data, header)? as usize;
        let Some(section_name) = c_string(names, name_offset) else {
            continue;
        };
        if section_name != ".modinfo" {
            continue;
        }
        let offset = usize::try_from(read_u64(&data, header + 24)?)
            .context(".modinfo offset is too large")?;
        let size =
            usize::try_from(read_u64(&data, header + 32)?).context(".modinfo size is too large")?;
        let section = data
            .get(offset..offset.saturating_add(size))
            .context(".modinfo section is out of bounds")?;
        return Ok(parse_modinfo(section));
    }
    Ok(ModInfo {
        name: None,
        vermagic: String::new(),
        depends: Vec::new(),
        softdep: Vec::new(),
    })
}

fn section_header(
    data: &[u8],
    table_offset: usize,
    entry_size: usize,
    index: usize,
) -> Result<usize> {
    let offset = table_offset
        .checked_add(
            entry_size
                .checked_mul(index)
                .context("section header offset is too large")?,
        )
        .context("section header offset is too large")?;
    let end = offset
        .checked_add(entry_size)
        .context("section header is too large")?;
    if end > data.len() {
        bail!("section header {index} is out of bounds");
    }
    Ok(offset)
}

fn read_u16(data: &[u8], offset: usize) -> Result<u16> {
    let end = offset.checked_add(2).context("ELF field is too large")?;
    let bytes = data
        .get(offset..end)
        .context("ELF field is out of bounds")?;
    Ok(u16::from_le_bytes([bytes[0], bytes[1]]))
}

fn read_u32(data: &[u8], offset: usize) -> Result<u32> {
    let end = offset.checked_add(4).context("ELF field is too large")?;
    let bytes = data
        .get(offset..end)
        .context("ELF field is out of bounds")?;
    let array: [u8; 4] = bytes.try_into().context("ELF u32 field")?;
    Ok(u32::from_le_bytes(array))
}

fn read_u64(data: &[u8], offset: usize) -> Result<u64> {
    let end = offset.checked_add(8).context("ELF field is too large")?;
    let bytes = data
        .get(offset..end)
        .context("ELF field is out of bounds")?;
    let array: [u8; 8] = bytes.try_into().context("ELF u64 field")?;
    Ok(u64::from_le_bytes(array))
}

fn c_string(data: &[u8], offset: usize) -> Option<String> {
    let tail = data.get(offset..)?;
    let end = tail.iter().position(|byte| *byte == 0)?;
    String::from_utf8(tail[..end].to_vec()).ok()
}

fn parse_modinfo(section: &[u8]) -> ModInfo {
    let mut name = None;
    let mut vermagic = String::new();
    let mut depends = Vec::new();
    let mut softdep = Vec::new();
    let mut start = 0;
    while start < section.len() {
        let end = section[start..]
            .iter()
            .position(|byte| *byte == 0)
            .map_or(section.len(), |position| start + position);
        let entry = String::from_utf8_lossy(&section[start..end]);
        if let Some(value) = entry.strip_prefix("name=") {
            let value = value.trim();
            if !value.is_empty() {
                name = canonical_name(value);
            }
        } else if let Some(value) = entry.strip_prefix("vermagic=") {
            value.trim().clone_into(&mut vermagic);
        } else if let Some(value) = entry.strip_prefix("depends=") {
            depends.extend(value.split([',', ' ', '\t']).filter_map(canonical_name));
        } else if let Some(value) = entry.strip_prefix("softdep=") {
            softdep.extend(
                value
                    .split([',', ' ', '\t'])
                    .filter(|item| !item.ends_with(':') && !item.is_empty())
                    .filter_map(canonical_name),
            );
        }
        start = end.saturating_add(1);
    }
    ModInfo {
        name,
        vermagic,
        depends: canonical_dep_list(&depends),
        softdep: canonical_dep_list(&softdep),
    }
}
