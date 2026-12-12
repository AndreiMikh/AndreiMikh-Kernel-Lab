use std::ffi::{OsStr, OsString};
use std::fs::{self, File};
use std::io::{self, BufWriter, Read, Write};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::{FileTypeExt, MetadataExt};
use std::path::{Path, PathBuf};

use anyhow::{Context, Result, bail, ensure};
use clap::Parser;

const CPIO_MAGIC: &str = "070701";
const CPIO_TRAILER: &[u8] = b"TRAILER!!!";
const INITIAL_INODE: u32 = 300_000;
const TRAILER_BLOCK_ALIGN: u64 = 512;
const ZEROS: [u8; 512] = [0u8; 512];

/// Pack directories into a newc cpio archive for Android boot ramdisks.
#[derive(clap::Args, Debug)]
pub struct MkbootfsArgs {
    /// Ignored compatibility flag from AOSP mkbootfs
    #[allow(dead_code)]
    #[arg(short = 'd', value_name = "DIR")]
    pub target_out_path: Option<PathBuf>,

    /// Optional canned fs_config file overriding uid, gid, and mode
    #[arg(short = 'f', value_name = "FILE")]
    pub canned_config: Option<PathBuf>,

    /// Source directories to pack, optionally suffixed with =<prefix>
    #[arg(required = true)]
    pub directories: Vec<OsString>,
}

#[derive(Parser, Debug)]
#[command(name = "mkbootfs")]
struct StandaloneArgs {
    #[command(flatten)]
    args: MkbootfsArgs,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FsConfigEntry {
    pub path: Vec<u8>,
    pub uid: u32,
    pub gid: u32,
    pub mode: u32,
}

pub fn run(args: &MkbootfsArgs) -> Result<()> {
    let canned = args
        .canned_config
        .as_deref()
        .map(read_canned_config)
        .transpose()?;
    let stdout = io::stdout();
    let lock = stdout.lock();
    pack_directories(&args.directories, canned.as_deref(), lock)
}

pub fn run_standalone() -> Result<()> {
    let parsed = StandaloneArgs::parse();
    run(&parsed.args)
}

fn read_canned_config(path: &Path) -> Result<Vec<FsConfigEntry>> {
    let content = fs::read_to_string(path)
        .with_context(|| format!("failed to read canned fs_config '{}'", path.display()))?;
    parse_canned_config(&content)
}

fn parse_canned_config(content: &str) -> Result<Vec<FsConfigEntry>> {
    let mut entries = Vec::new();
    for (idx, line) in content.lines().enumerate() {
        if line.trim().is_empty() {
            continue;
        }
        let line_no = idx + 1;
        let starts_with_ws = line.starts_with(char::is_whitespace);
        let mut parts = line.split_whitespace();
        let entry_path = if starts_with_ws {
            Vec::new()
        } else {
            parts
                .next()
                .with_context(|| format!("missing path on line {line_no}"))?
                .as_bytes()
                .to_vec()
        };
        let uid: u32 = parts
            .next()
            .with_context(|| format!("missing uid on line {line_no}"))?
            .parse()
            .with_context(|| format!("invalid uid on line {line_no}"))?;
        let gid: u32 = parts
            .next()
            .with_context(|| format!("missing gid on line {line_no}"))?
            .parse()
            .with_context(|| format!("invalid gid on line {line_no}"))?;
        let mode_str = parts
            .next()
            .with_context(|| format!("missing mode on line {line_no}"))?;
        let mode = u32::from_str_radix(mode_str, 8)
            .with_context(|| format!("invalid octal mode '{mode_str}' on line {line_no}"))?;
        entries.push(FsConfigEntry {
            path: entry_path,
            uid,
            gid,
            mode,
        });
    }
    Ok(entries)
}

fn split_dir_and_prefix(spec: &OsStr) -> (PathBuf, Vec<u8>) {
    let full_path = Path::new(spec);
    if full_path.is_dir() {
        return (full_path.to_path_buf(), Vec::new());
    }
    let bytes = spec.as_bytes();
    if let Some(eq_pos) = bytes.iter().position(|&b| b == b'=') {
        let dir = PathBuf::from(OsStr::from_bytes(&bytes[..eq_pos]));
        let prefix = trim_slashes(&bytes[eq_pos + 1..]).to_vec();
        return (dir, prefix);
    }
    (full_path.to_path_buf(), Vec::new())
}

fn trim_slashes(mut bytes: &[u8]) -> &[u8] {
    while let Some(rest) = bytes.strip_prefix(b"/") {
        bytes = rest;
    }
    while let Some(rest) = bytes.strip_suffix(b"/") {
        bytes = rest;
    }
    bytes
}

#[cfg(any(target_os = "linux", target_os = "android"))]
const fn decode_rdev(rdev: u64) -> (u32, u32) {
    let major = ((rdev >> 8) & 0xfff) | ((rdev >> 32) & !0xfff);
    let minor = (rdev & 0xff) | ((rdev >> 12) & !0xff);
    (major as u32, minor as u32)
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
const fn decode_rdev(rdev: u64) -> (u32, u32) {
    (((rdev >> 24) & 0xff) as u32, (rdev & 0x00ff_ffff) as u32)
}

struct CpioHeader {
    ino: u32,
    mode: u32,
    uid: u32,
    gid: u32,
    nlink: u32,
    filesize: u32,
    rdev_major: u32,
    rdev_minor: u32,
}

struct CpioWriter<'a, W: Write> {
    writer: BufWriter<W>,
    total_size: u64,
    next_inode: u32,
    canned_config: Option<&'a [FsConfigEntry]>,
}

impl<'a, W: Write> CpioWriter<'a, W> {
    fn new(writer: W, canned_config: Option<&'a [FsConfigEntry]>) -> Self {
        Self {
            writer: BufWriter::new(writer),
            total_size: 0,
            next_inode: INITIAL_INODE,
            canned_config,
        }
    }

    fn write_all(&mut self, data: &[u8]) -> Result<()> {
        self.writer.write_all(data)?;
        self.total_size += data.len() as u64;
        Ok(())
    }

    fn pad_to(&mut self, align: u64) -> Result<()> {
        let rem = self.total_size % align;
        if rem != 0 {
            let pad = (align - rem) as usize;
            let mut remaining = pad;
            while remaining > 0 {
                let chunk = remaining.min(ZEROS.len());
                self.write_all(&ZEROS[..chunk])?;
                remaining -= chunk;
            }
        }
        Ok(())
    }

    fn resolve_attrs(&self, cpio_path: &[u8], raw_mode: u32) -> Result<(u32, u32, u32)> {
        let Some(entries) = self.canned_config else {
            return Ok((0, 0, raw_mode));
        };
        let mut fallback: Option<&FsConfigEntry> = None;
        for entry in entries {
            if entry.path.is_empty() {
                fallback = Some(entry);
            }
            if entry.path == cpio_path {
                let mode = (raw_mode & !0o7777) | (entry.mode & 0o7777);
                return Ok((entry.uid, entry.gid, mode));
            }
        }
        let default = fallback.context("canned fs_config has no default entry")?;
        let mode = (raw_mode & !0o7777) | (default.mode & 0o7777);
        Ok((default.uid, default.gid, mode))
    }

    fn write_header(&mut self, name: &[u8], hdr: &CpioHeader) -> Result<()> {
        ensure!(
            !name.contains(&0),
            "cpio entry name cannot contain NUL byte"
        );
        self.pad_to(4)?;
        let namesize = u32::try_from(name.len() + 1).context("cpio entry name too long")?;
        let header = format!(
            "{CPIO_MAGIC}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}{:08x}",
            hdr.ino,
            hdr.mode,
            hdr.uid,
            hdr.gid,
            hdr.nlink,
            0u32, // mtime
            hdr.filesize,
            0u32, // devmajor
            0u32, // devminor
            hdr.rdev_major,
            hdr.rdev_minor,
            namesize,
            0u32, // check
        );
        self.write_all(header.as_bytes())?;
        self.write_all(name)?;
        self.write_all(&[0u8])?;
        self.pad_to(4)?;
        Ok(())
    }

    const fn alloc_inode(&mut self) -> u32 {
        let ino = self.next_inode;
        self.next_inode = self.next_inode.wrapping_add(1);
        ino
    }

    fn archive_dir(&mut self, dir: &Path, prefix: &[u8]) -> Result<()> {
        let read_dir = fs::read_dir(dir)
            .with_context(|| format!("cannot open directory '{}'", dir.display()))?;
        let mut entries = Vec::new();
        for entry in read_dir {
            let entry =
                entry.with_context(|| format!("failed reading directory '{}'", dir.display()))?;
            let file_name = entry.file_name();
            let name_bytes = file_name.as_bytes();
            if name_bytes == b"." || name_bytes == b".." {
                continue;
            }
            entries.push((name_bytes.to_vec(), entry.path()));
        }
        entries.sort_unstable_by(|a, b| a.0.cmp(&b.0));

        let mut cpio_name = Vec::new();
        for (name_bytes, entry_path) in entries {
            cpio_name.clear();
            if !prefix.is_empty() {
                cpio_name.extend_from_slice(prefix);
                cpio_name.push(b'/');
            }
            cpio_name.extend_from_slice(&name_bytes);
            self.archive_entry(&entry_path, &cpio_name)?;
        }
        Ok(())
    }

    fn archive_entry(&mut self, path: &Path, cpio_name: &[u8]) -> Result<()> {
        let meta = fs::symlink_metadata(path)
            .with_context(|| format!("could not stat '{}'", path.display()))?;
        let file_type = meta.file_type();
        let (uid, gid, mode) = self.resolve_attrs(cpio_name, meta.mode())?;

        if file_type.is_file() {
            let size_u64 = meta.len();
            let filesize = u32::try_from(size_u64)
                .with_context(|| format!("file '{}' exceeds 4 GiB cpio limit", path.display()))?;
            let file = File::open(path)
                .with_context(|| format!("cannot open '{}' for read", path.display()))?;
            let ino = self.alloc_inode();
            self.write_header(
                cpio_name,
                &CpioHeader {
                    ino,
                    mode,
                    uid,
                    gid,
                    nlink: 1,
                    filesize,
                    rdev_major: 0,
                    rdev_minor: 0,
                },
            )?;
            let copied = io::copy(&mut file.take(size_u64), &mut self.writer)
                .with_context(|| format!("cannot read '{}'", path.display()))?;
            ensure!(
                copied == size_u64,
                "short read on '{}': expected {size_u64} bytes, got {copied}",
                path.display()
            );
            self.total_size += copied;
            self.pad_to(4)?;
        } else if file_type.is_dir() {
            let ino = self.alloc_inode();
            self.write_header(
                cpio_name,
                &CpioHeader {
                    ino,
                    mode,
                    uid,
                    gid,
                    nlink: 1,
                    filesize: 0,
                    rdev_major: 0,
                    rdev_minor: 0,
                },
            )?;
            self.archive_dir(path, cpio_name)?;
        } else if file_type.is_symlink() {
            let target = fs::read_link(path)
                .with_context(|| format!("cannot read symlink '{}'", path.display()))?;
            let target_bytes = target.as_os_str().as_bytes();
            let filesize = u32::try_from(target_bytes.len())
                .with_context(|| format!("symlink target too long for '{}'", path.display()))?;
            let ino = self.alloc_inode();
            self.write_header(
                cpio_name,
                &CpioHeader {
                    ino,
                    mode,
                    uid,
                    gid,
                    nlink: 1,
                    filesize,
                    rdev_major: 0,
                    rdev_minor: 0,
                },
            )?;
            self.write_all(target_bytes)?;
            self.pad_to(4)?;
        } else if file_type.is_char_device() || file_type.is_block_device() {
            let (rdev_major, rdev_minor) = decode_rdev(meta.rdev());
            let ino = self.alloc_inode();
            self.write_header(
                cpio_name,
                &CpioHeader {
                    ino,
                    mode,
                    uid,
                    gid,
                    nlink: 1,
                    filesize: 0,
                    rdev_major,
                    rdev_minor,
                },
            )?;
        } else if file_type.is_fifo() || file_type.is_socket() {
            let ino = self.alloc_inode();
            self.write_header(
                cpio_name,
                &CpioHeader {
                    ino,
                    mode,
                    uid,
                    gid,
                    nlink: 1,
                    filesize: 0,
                    rdev_major: 0,
                    rdev_minor: 0,
                },
            )?;
        } else {
            bail!(
                "unsupported file type for '{}' (mode {:#o})",
                path.display(),
                meta.mode()
            );
        }
        Ok(())
    }

    fn finish(mut self) -> Result<()> {
        self.write_header(
            CPIO_TRAILER,
            &CpioHeader {
                ino: 0,
                mode: 0,
                uid: 0,
                gid: 0,
                nlink: 1,
                filesize: 0,
                rdev_major: 0,
                rdev_minor: 0,
            },
        )?;
        self.pad_to(TRAILER_BLOCK_ALIGN)?;
        self.writer.flush()?;
        Ok(())
    }
}

pub fn pack_directories<W: Write>(
    directories: &[OsString],
    canned_config: Option<&[FsConfigEntry]>,
    writer: W,
) -> Result<()> {
    ensure!(!directories.is_empty(), "no directories to process");
    let mut cpio = CpioWriter::new(writer, canned_config);
    for spec in directories {
        let (dir, prefix) = split_dir_and_prefix(spec);
        cpio.archive_dir(&dir, &prefix)?;
    }
    cpio.finish()
}

#[cfg(test)]
mod tests {
    use super::*;
    use android_bootimg::cpio::Cpio;
    use std::os::unix::fs::{PermissionsExt, symlink};
    use tempfile::TempDir;

    #[test]
    fn packs_files_dirs_dotfiles_and_dangling_symlinks() {
        let tmp = TempDir::new().unwrap();
        let root = tmp.path();

        fs::create_dir_all(root.join(".backup")).unwrap();
        fs::create_dir_all(root.join("system/bin")).unwrap();
        fs::create_dir_all(root.join("empty_dir")).unwrap();
        fs::create_dir_all(root.join("root")).unwrap();

        fs::write(root.join("init"), b"#!/system/bin/sh\n").unwrap();
        fs::set_permissions(root.join("init"), fs::Permissions::from_mode(0o750)).unwrap();

        fs::write(root.join(".backup/.magisk"), b"KEEPVERITY=true\n").unwrap();
        fs::set_permissions(
            root.join(".backup/.magisk"),
            fs::Permissions::from_mode(0o600),
        )
        .unwrap();

        fs::write(root.join("root/keep.txt"), b"ok").unwrap();
        symlink("/system/bin/toybox", root.join("system/bin/sh")).unwrap();

        let mut archive = Vec::new();
        pack_directories(&[root.as_os_str().to_os_string()], None, &mut archive).unwrap();

        assert_eq!(archive.len() as u64 % TRAILER_BLOCK_ALIGN, 0);

        let parsed = Cpio::load_from_data(&archive).expect("valid cpio archive");
        assert!(parsed.exists("init"));
        assert!(parsed.exists(".backup"));
        assert!(parsed.exists(".backup/.magisk"));
        assert!(parsed.exists("system"));
        assert!(parsed.exists("system/bin"));
        assert!(parsed.exists("system/bin/sh"));
        assert!(parsed.exists("empty_dir"));
        assert!(parsed.exists("root"));
        assert!(parsed.exists("root/keep.txt"));
        assert!(parsed.is_magisk_patched());

        let init = parsed.entry_by_name("init").unwrap();
        assert_eq!(init.data(), Some(b"#!/system/bin/sh\n".as_slice()));
        assert_eq!(init.to_string(), "-rwxr-x---\t0\t0\t17\t0:0");

        let magisk = parsed.entry_by_name(".backup/.magisk").unwrap();
        assert_eq!(magisk.data(), Some(b"KEEPVERITY=true\n".as_slice()));
        assert_eq!(magisk.to_string(), "-rw-------\t0\t0\t16\t0:0");

        let sh = parsed.entry_by_name("system/bin/sh").unwrap();
        assert_eq!(sh.data(), Some(b"/system/bin/toybox".as_slice()));
        assert_eq!(sh.to_string(), "lrwxrwxrwx\t0\t0\t18\t0:0");
    }

    #[test]
    fn supports_directory_prefix_and_canned_config() {
        let tmp = TempDir::new().unwrap();
        let src = tmp.path().join("src");
        fs::create_dir_all(&src).unwrap();
        fs::write(src.join("file.txt"), b"hello").unwrap();

        let mut spec = src.as_os_str().to_os_string();
        spec.push("=/vendor/overlay/");

        let config =
            parse_canned_config(" 0 2000 0755\nvendor/overlay/file.txt 1000 1000 0640\n").unwrap();

        let mut archive = Vec::new();
        pack_directories(&[spec], Some(&config), &mut archive).unwrap();

        let parsed = Cpio::load_from_data(&archive).expect("valid cpio archive");
        let entry = parsed.entry_by_name("vendor/overlay/file.txt").unwrap();
        assert_eq!(entry.data(), Some(b"hello".as_slice()));
        assert_eq!(entry.to_string(), "-rw-r-----\t1000\t1000\t5\t0:0");
    }

    #[test]
    fn parses_standalone_cli_arguments() {
        let parsed = StandaloneArgs::try_parse_from([
            "mkbootfs",
            "-d",
            "/out",
            "-f",
            "/tmp/fs_config",
            "/tmp/ramdisk",
            "/tmp/extra=vendor",
        ])
        .unwrap();
        assert_eq!(parsed.args.target_out_path, Some(PathBuf::from("/out")));
        assert_eq!(
            parsed.args.canned_config,
            Some(PathBuf::from("/tmp/fs_config"))
        );
        assert_eq!(
            parsed.args.directories,
            vec![
                OsString::from("/tmp/ramdisk"),
                OsString::from("/tmp/extra=vendor")
            ]
        );
    }

    #[test]
    fn decodes_linux_device_numbers() {
        let console = (0x5_u64 << 8) | 0x1_u64;
        assert_eq!(decode_rdev(console), (5, 1));

        let extended =
            ((0x0103_u64 & 0xfff) << 8) | (0x012c_u64 & 0xff) | ((0x012c_u64 & !0xff) << 12);
        assert_eq!(decode_rdev(extended), (259, 300));
    }

    #[test]
    fn rejects_missing_directory() {
        let tmp = TempDir::new().unwrap();
        let missing = tmp.path().join("does-not-exist");
        let mut archive = Vec::new();
        let err = pack_directories(&[missing.into_os_string()], None, &mut archive).unwrap_err();
        assert!(err.to_string().contains("cannot open directory"));
    }
}
