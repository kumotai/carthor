use crate::cart_save_data::{CartFormat, CartSaveData};
use crate::error::Error;
use crate::file_system::{FileSystem, FileSystemDir, FileSystemFile};
use crate::memory_file::MemoryFile;
use crate::random_access_file::RandomAccessFile;
use crate::Resource;
use std::collections::{BTreeMap, HashSet};
use std::io::Read;
use std::path::Path;
use std::rc::Rc;

type Name = [u8; 16];
type Directory = BTreeMap<Name, Entry>;

#[derive(PartialEq, Eq)]
enum Entry {
    File(Vec<u8>),
    Directory(Directory),
}

struct Budget {
    bytes: usize,
    entries: usize,
}

impl Budget {
    fn new(size: usize) -> Self {
        Self { bytes: size, entries: 2048 }
    }

    fn take(&mut self, bytes: usize) -> Result<(), Error> {
        self.bytes = self.bytes.checked_sub(bytes).ok_or(Error::SizeMismatch)?;
        self.entries = self.entries.checked_sub(1).ok_or(Error::SizeMismatch)?;
        Ok(())
    }
}

impl Resource {
    /// Rebuilds an authenticated cartridge archive in memory using the complete
    /// game-file directory. The resource must contain the original card's
    /// cryptographic inputs. Calling this method never accesses USB.
    pub fn rebuild_cart_save(&self, original: &[u8], save_directory: &Path) -> Result<Vec<u8>, Error> {
        rebuild(original, save_directory, &self.get_cart_format()?)
    }

    /// Early titles can use the two plaintext IDs from the reader instead of a
    /// per-cartridge private-header file. The source image must authenticate
    /// before any edited file is applied.
    pub fn rebuild_early_cart_save(
        &self, original: &[u8], save_directory: &Path, live_ids: [u8; 8],
    ) -> Result<Vec<u8>, Error> {
        rebuild(original, save_directory, &self.get_cart_format_with_live_ids(Some(live_ids))?)
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "C" fn carthor_rebuild_early(
    original: *const u8, length: usize, ids: *const u8,
    boot_rom: *const std::ffi::c_char, game: *const std::ffi::c_char,
    edited: *const std::ffi::c_char, destination: *const std::ffi::c_char,
) -> i32 {
    if length != 0x20000 || original.is_null() || ids.is_null()
        || [boot_rom, game, edited, destination].iter().any(|p| p.is_null())
    {
        return -1;
    }
    let outcome = std::panic::catch_unwind(|| {
        let path = |p| std::ffi::CStr::from_ptr(p).to_str().map_err(|_| Error::InvalidValue);
        let resource = Resource::new(
            Some(path(boot_rom)?.to_owned()), None, None, None, None, None,
            Some(path(game)?.to_owned()), None, None, None,
        )?;
        let original = std::slice::from_raw_parts(original, length);
        let mut live_ids = [0; 8];
        live_ids.copy_from_slice(std::slice::from_raw_parts(ids, 8));
        let rebuilt = resource.rebuild_early_cart_save(original, Path::new(path(edited)?), live_ids)?;
        if rebuilt == original { return Ok(0); }
        let mut file = std::fs::OpenOptions::new().write(true).create_new(true).open(path(destination)?)?;
        std::io::Write::write_all(&mut file, &rebuilt)?;
        file.sync_all()?;
        Ok(1)
    });
    match outcome {
        Ok(Ok(result)) => result,
        Ok(Err(Error::SignatureMismatch | Error::MagicMismatch)) => -3,
        Ok(Err(Error::IO(_))) => -2,
        Ok(Err(Error::Unsupported | Error::BrokenGame)) => -4,
        _ => -1,
    }
}

fn encode_name(name: &str) -> Result<Name, Error> {
    if name.is_empty() || name.len() > 16 || matches!(name, "." | "..")
        || name.contains(['/', '\\', ':']) || name.contains(char::is_control) {
        return Err(Error::InvalidValue);
    }
    let mut encoded = [0; 16];
    encoded[..name.len()].copy_from_slice(name.as_bytes());
    Ok(encoded)
}

fn read_folder(path: &Path, depth: usize, budget: &mut Budget) -> Result<Directory, Error> {
    if depth > 32 || !std::fs::symlink_metadata(path)?.file_type().is_dir() {
        return Err(Error::InvalidValue);
    }
    let mut children = Directory::new();
    for node in std::fs::read_dir(path)? {
        let node = node?;
        let name = encode_name(node.file_name().to_str().ok_or(Error::InvalidValue)?)?;
        let kind = node.file_type()?;
        let data = if kind.is_dir() {
            budget.take(0)?;
            Entry::Directory(read_folder(&node.path(), depth + 1, budget)?)
        } else if kind.is_file() {
            let file = std::fs::File::open(node.path())?;
            let mut data = Vec::new();
            file.take(budget.bytes as u64 + 1).read_to_end(&mut data)?;
            budget.take(data.len())?;
            Entry::File(data)
        } else {
            return Err(Error::InvalidValue);
        };
        children.insert(name, data);
    }
    Ok(children)
}

fn read_archive(
    save: &CartSaveData, inode: u32, depth: usize, budget: &mut Budget,
    visited: &mut HashSet<u32>,
) -> Result<Directory, Error> {
    if depth > 32 || !visited.insert(inode) {
        return Err(Error::InvalidValue);
    }
    let dir = save.open_dir(inode)?;
    let mut children = Directory::new();
    for (name, id) in dir.list_sub_dir()? {
        budget.take(0)?;
        let subdir = read_archive(save, id, depth + 1, budget, visited)?;
        if children.insert(name, Entry::Directory(subdir)).is_some() {
            return Err(Error::InvalidValue);
        }
    }
    for (name, id) in dir.list_sub_file()? {
        let file = save.open_file(id)?;
        budget.take(file.len())?;
        let mut data = vec![0; file.len()];
        file.read(0, &mut data)?;
        if children.insert(name, Entry::File(data)).is_some() {
            return Err(Error::InvalidValue);
        }
    }
    Ok(children)
}

fn shares_file(original: &Directory, edited: &Directory) -> bool {
    original.iter().any(|(name, old)| match (old, edited.get(name)) {
        (Entry::File(_), Some(Entry::File(_))) => true,
        (Entry::Directory(a), Some(Entry::Directory(b))) => shares_file(a, b),
        _ => false,
    })
}

type CartDir = <CartSaveData as FileSystem>::DirType;

fn release_unused_space(dir: &CartDir, original: &Directory, edited: &Directory) -> Result<(), Error> {
    for (name, old) in original {
        match (old, edited.get(name)) {
            (Entry::File(old), Some(Entry::File(bytes))) => {
                if bytes.len() < old.len() { dir.open_sub_file(*name)?.resize(bytes.len())?; }
            }
            (Entry::Directory(old), Some(Entry::Directory(children))) =>
                release_unused_space(&dir.open_sub_dir(*name)?, old, children)?,
            (Entry::File(_), _) => dir.open_sub_file(*name)?.delete()?,
            (Entry::Directory(children), _) => {
                let subdir = dir.open_sub_dir(*name)?;
                release_unused_space(&subdir, children, &Directory::new())?;
                subdir.delete()?;
            }
        }
    }
    Ok(())
}

fn apply_folder(dir: &CartDir, original: &Directory, edited: &Directory) -> Result<(), Error> {
    for (name, entry) in edited {
        match (entry, original.get(name)) {
            (Entry::Directory(children), Some(Entry::Directory(old))) =>
                apply_folder(&dir.open_sub_dir(*name)?, old, children)?,
            (Entry::Directory(children), _) =>
                apply_folder(&dir.new_sub_dir(*name)?, &Directory::new(), children)?,
            (Entry::File(bytes), Some(Entry::File(old))) if bytes == old => (),
            (Entry::File(bytes), old) => {
                let mut file = if matches!(old, Some(Entry::File(_))) {
                    dir.open_sub_file(*name)?
                } else {
                    dir.new_sub_file(*name, bytes.len())?
                };
                if file.len() != bytes.len() { file.resize(bytes.len())?; }
                if !bytes.is_empty() { file.write(0, bytes)?; }
                file.commit()?;
            }
        }
    }
    Ok(())
}

fn rebuild(original: &[u8], directory: &Path, format: &CartFormat) -> Result<Vec<u8>, Error> {
    let size = original.len();
    if !matches!(size, 0x20000 | 0x80000 | 0x100000) {
        return Err(Error::Unsupported);
    }
    let image = Rc::new(MemoryFile::new(original.to_vec()));
    let save = CartSaveData::new(image.clone(), format)?;
    let before = read_archive(&save, 1, 0, &mut Budget::new(size), &mut HashSet::new())?;
    let edited = read_folder(directory, 0, &mut Budget::new(size))?;
    if !shares_file(&before, &edited) {
        return Err(Error::InvalidValue);
    }
    if edited == before { return Ok(original.to_vec()); }
    let root = save.open_root()?;
    release_unused_space(&root, &before, &edited)?;
    apply_folder(&root, &before, &edited)?;
    save.commit()?;
    let mut rebuilt = vec![0; size];
    image.read(0, &mut rebuilt)?;
    let reopened = CartSaveData::new(Rc::new(MemoryFile::new(rebuilt.clone())), format)?;
    if read_archive(&reopened, 1, 0, &mut Budget::new(size), &mut HashSet::new())? != edited {
        return Err(Error::HashMismatch);
    }
    Ok(rebuilt)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::save_data::{SaveDataBlockType, SaveDataFormatParam};

    #[test]
    fn early_game_image_and_live_ids_rebuild_without_a_private_header() -> Result<(), Error> {
        let dir = std::env::temp_dir().join(format!("carthor-live-ids-{:032x}", rand::random::<u128>()));
        std::fs::create_dir(&dir)?;
        let result = (|| {
            let boot_path = dir.join("synthetic-boot.bin");
            let game_path = dir.join("synthetic-game.cci");
            let edited = dir.join("edited");
            let mut boot = vec![0; 65536];
            boot[0xd9d0..0xd9e0].fill(0x3c);
            boot[0xd9e0..0xd9f0].fill(0xa5);
            boot[0xd9f0..0xda00].fill(0x55);
            std::fs::write(&boot_path, boot)?;
            let mut game = vec![0; 0x5000];
            game[0x100..0x104].copy_from_slice(b"NCSD");
            game[0x18d] = 1;
            game[0x120..0x124].copy_from_slice(&0x20u32.to_le_bytes());
            game[0x124..0x128].copy_from_slice(&8u32.to_le_bytes());
            game[0x4100..0x4104].copy_from_slice(b"NCCH");
            game[0x4180..0x4184].copy_from_slice(&0x400u32.to_le_bytes());
            game[0x418f] = 4;
            game[0x4600..0x4608].copy_from_slice(b"testsign");
            std::fs::write(&game_path, &game)?;
            let id = *b"TESTCARD";
            let mut key_y = [0; 16];
            key_y[..8].copy_from_slice(b"testsign");
            key_y[8..].copy_from_slice(&id);
            let format = CartFormat {
                wear_leveling: true, key: crate::scramble([0x55; 16], key_y),
                key_cmac: crate::scramble([0xa5; 16], key_y), repeat_ctr: true,
            };
            let raw = Rc::new(MemoryFile::new(vec![0; 0x20000]));
            let params = SaveDataFormatParam {
                block_type: SaveDataBlockType::Small, max_dir: 12, dir_buckets: 17,
                max_file: 12, file_buckets: 17, duplicate_data: false,
            };
            CartSaveData::format(raw.clone(), &format, &params)?;
            let save = CartSaveData::new(raw.clone(), &format)?;
            let slot = save.open_root()?.new_sub_file(encode_name("slot0.dat")?, 3)?;
            slot.write(0, b"old")?;
            slot.commit()?;
            save.commit()?;
            let mut original = vec![0; raw.len()];
            raw.read(0, &mut original)?;
            std::fs::create_dir(&edited)?;
            std::fs::write(edited.join("slot0.dat"), b"new")?;
            let resource = Resource::new(Some(boot_path.to_string_lossy().into_owned()), None, None, None,
                None, None, Some(game_path.to_string_lossy().into_owned()), None, None, None)?;
            let rebuilt = resource.rebuild_early_cart_save(&original, &edited, id)?;
            assert_ne!(rebuilt, original);
            assert_eq!(resource.rebuild_early_cart_save(&rebuilt, &edited, id)?, rebuilt);
            assert!(resource.rebuild_early_cart_save(&original, &edited, *b"BAD CARD").is_err());

            // A GodMode9 cartridge dump can retain the encrypted NCCH extended header.
            let encrypted_path = dir.join("encrypted-game.3ds");
            let partition_id = *b"TESTPART";
            game[0x4108..0x4110].copy_from_slice(&partition_id);
            game[0x4112..0x4114].copy_from_slice(&2u16.to_le_bytes());
            game[0x418f] = 0;
            game[0x4000..0x4010].fill(0x4b);
            let mut ctr = [0; 16];
            ctr[..8].copy_from_slice(&partition_id);
            ctr[..8].reverse();
            ctr[8] = 1;
            let extheader = Rc::new(MemoryFile::new(vec![0; 0x408]));
            crate::aes_ctr_file::AesCtrFile::new(extheader.clone(), crate::scramble([0x3c; 16], [0x4b; 16]), ctr, false)
                .write(0, &game[0x4200..0x4608])?;
            extheader.read(0, &mut game[0x4200..0x4608])?;
            std::fs::write(&encrypted_path, game)?;
            let encrypted_resource = Resource::new(Some(boot_path.to_string_lossy().into_owned()), None, None, None,
                None, None, Some(encrypted_path.to_string_lossy().into_owned()), None, None, None)?;
            assert_eq!(encrypted_resource.rebuild_early_cart_save(&original, &edited, id)?, rebuilt);
            if let Some(path) = std::env::var_os("CARTHOR_EARLY_ANDROID_FIXTURE") {
                let path = std::path::PathBuf::from(path);
                std::fs::create_dir(&path)?;
                std::fs::copy(boot_path, path.join("boot.bin"))?;
                std::fs::copy(game_path, path.join("game.cci"))?;
                std::fs::write(path.join("original.sav"), original)?;
                std::fs::write(path.join("expected.sav"), rebuilt)?;
                std::fs::create_dir(path.join("edited"))?;
                std::fs::copy(edited.join("slot0.dat"), path.join("edited/slot0.dat"))?;
            }
            Ok(())
        })();
        std::fs::remove_dir_all(dir)?;
        result
    }

    #[test]
    fn rebuild_checks_signature_and_reopens_edited_tree() -> Result<(), Error> {
        let dir = std::env::temp_dir().join(format!("carthor-rebuild-{:032x}", rand::random::<u128>()));
        std::fs::create_dir(&dir)?;
        let result = (|| {
            let format = CartFormat {
                wear_leveling: true, key: [0x55; 16], key_cmac: [0xa5; 16], repeat_ctr: true,
            };
            let raw = Rc::new(MemoryFile::new(vec![0; 0x20000]));
            let params = SaveDataFormatParam {
                block_type: SaveDataBlockType::Small, max_dir: 12, dir_buckets: 17,
                max_file: 12, file_buckets: 17, duplicate_data: false,
            };
            CartSaveData::format(raw.clone(), &format, &params)?;
            let save = CartSaveData::new(raw.clone(), &format)?;
            let file = save.open_root()?.new_sub_file(encode_name("slot0.dat")?, 3)?;
            file.write(0, b"old")?;
            file.commit()?;
            let stale = save.open_root()?.new_sub_dir(encode_name("stale")?)?;
            stale.new_sub_file(encode_name("old.dat")?, 0)?;
            let large = save.open_root()?.new_sub_file(encode_name("slot1.dat")?, 4096)?;
            large.write(0, &[0x19; 4096])?;
            large.commit()?;
            save.commit()?;
            let mut original = vec![0; raw.len()];
            raw.read(0, &mut original)?;

            std::fs::write(dir.join("slot0.dat"), b"new, longer progress")?;
            std::fs::write(dir.join("slot1.dat"), b"small")?;
            std::fs::create_dir(dir.join("extras"))?;
            std::fs::write(dir.join("extras").join("badge.dat"), b"earned")?;
            let edited = rebuild(&original, &dir, &format)?;
            assert_ne!(original, edited);
            assert_eq!(rebuild(&edited, &dir, &format)?, edited);
            let wrong = CartFormat { key_cmac: [0x33; 16], ..format };
            assert!(matches!(rebuild(&original, &dir, &wrong), Err(Error::SignatureMismatch)));
            assert!(rebuild(&original, &dir.join("extras"), &format).is_err());
            Ok(())
        })();
        std::fs::remove_dir_all(dir)?;
        result
    }
}
