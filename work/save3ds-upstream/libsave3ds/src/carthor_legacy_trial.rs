use super::*;
use crate::file_system::{FileSystem, FileSystemDir, FileSystemFile};
use crate::memory_file::MemoryFile;
use crate::random_access_file::RandomAccessFile;
use crate::wear_leveling::WearLeveling;
use std::collections::{HashMap, HashSet};

fn save_name(name: [u8; 16]) -> Result<String, Error> {
    let end = name.iter().position(|&byte| byte == 0).unwrap_or(name.len());
    let part = std::str::from_utf8(&name[..end]).map_err(|_| Error::InvalidValue)?;
    if part.is_empty() || part == "." || part == ".." || part.contains(['/', '\\', ':']) || part.contains(char::is_control) {
        return Err(Error::InvalidValue);
    }
    Ok(part.to_owned())
}

fn walk_tree(
    save: &SaveData, inode: u32, depth: usize, output: Option<&Path>, visited: &mut HashSet<u32>,
) -> Result<usize, Error> {
    if depth > 32 || !visited.insert(inode) {
        return Err(Error::InvalidValue);
    }
    let directory = save.open_dir(inode)?;
    let mut count = 0;
    for (entry, id) in directory.list_sub_file()? {
        let name = save_name(entry)?;
        let file = save.open_file(id)?;
        if file.len() > 1024 * 1024 {
            return Err(Error::InvalidValue);
        }
        let mut bytes = vec![0; file.len()];
        file.read(0, &mut bytes)?;
        if let Some(output) = output {
            let mut file = std::fs::OpenOptions::new().write(true).create_new(true).open(output.join(name))?;
            std::io::Write::write_all(&mut file, &bytes)?;
        }
        count += 1;
    }
    for (entry, id) in directory.list_sub_dir()? {
        let name = save_name(entry)?;
        let child = output.map(|dir| dir.join(name));
        if let Some(child) = &child {
            std::fs::create_dir(child)?;
        }
        count += walk_tree(save, id, depth + 1, child.as_deref(), visited)?;
    }
    Ok(count)
}

/// Extract a raw Card1 save that uses repeating CTR after validating DISA file integrity.
/// The output directory must be new. The caller owns cleanup if extraction fails.
pub fn recover_legacy_input(raw: Vec<u8>, output: Option<&Path>) -> Result<usize, Error> {
    if !raw.len().is_power_of_two() || !(128 * 1024..=1024 * 1024).contains(&raw.len()) {
        return Err(Error::Unsupported);
    }
    let wear = WearLeveling::new(Rc::new(MemoryFile::new(raw)))?;
    let mut logical = vec![0; wear.len()];
    wear.read(0, &mut logical)?;
    let mut counts = HashMap::<&[u8], usize>::new();
    for block in logical.chunks_exact(512) {
        if !block.iter().all(|&value| value == 0xff) {
            *counts.entry(block).or_default() += 1;
        }
    }
    let mut candidates: Vec<_> = counts.into_iter().filter(|&(_, count)| count > 1).collect();
    candidates.sort_unstable_by_key(|&(_, count)| std::cmp::Reverse(count));
    for (stream, _) in candidates {
        let plain: Vec<u8> = logical.iter().zip(stream.iter().cycle()).map(|(byte, key)| byte ^ key).collect();
        if plain.get(0x100..0x104) != Some(b"DISA") {
            continue;
        }
        if let Ok(save) = SaveData::new(Rc::new(MemoryFile::new(plain)), SaveDataType::Bare) {
            if let Ok(count) = walk_tree(&save, 1, 0, None, &mut HashSet::new()) {
                if count == 0 {
                    continue;
                }
                if let Some(output) = output {
                    std::fs::create_dir(output)?;
                    walk_tree(&save, 1, 0, Some(output), &mut HashSet::new())?;
                }
                return Ok(count);
            }
        }
    }
    Err(Error::Unsupported)
}

#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "C" fn carthor_extract_legacy(
    raw: *const u8, size: usize, path: *const u8, path_size: usize,
) -> i32 {
    if raw.is_null() || path.is_null() || !(128 * 1024..=1024 * 1024).contains(&size)
        || !(1..=4096).contains(&path_size)
    {
        return -1;
    }
    let result = std::panic::catch_unwind(|| {
        let raw = std::slice::from_raw_parts(raw, size);
        let path = std::str::from_utf8(std::slice::from_raw_parts(path, path_size))
            .map_err(|_| Error::InvalidValue)?;
        recover_legacy_input(raw.to_vec(), Some(Path::new(path)))
    });
    match result {
        Ok(Ok(count)) => count as i32,
        Ok(Err(Error::IO(_))) => -2,
        _ => -1,
    }
}

#[test]
fn check_physical_legacy_and_modern_archives() {
    let root = PathBuf::from(std::env::var_os("CARTHOR_ARCHIVE_FIXTURES").expect("fixture directory"));
    for (name, export) in [("Pilotwings original 108c47b5daf4.sav", false), ("Pilotwings current 7800a70c185f.sav", true)] {
        let out = std::env::var_os("CARTHOR_LEGACY_EXPORT").map(PathBuf::from);
        let destination = if export { out.as_deref() } else { None };
        let count = recover_legacy_input(std::fs::read(root.join(name)).unwrap(), destination).unwrap();
        assert!(count > 0);
        println!("Verified integrity hashes for {count} file(s) in {name}");
    }
    assert!(recover_legacy_input(std::fs::read(root.join("Ultra Moon current 8869271a065d.sav")).unwrap(), None).is_err());
    let mario = std::fs::read(root.join("Mario Kart 7 JP current 4cf5f1015752.sav")).unwrap();
    match recover_legacy_input(mario, None) {
        Ok(count) => println!("Mario Kart 7 JP: verified integrity hashes for {count} files"),
        Err(error) => println!("Mario Kart 7 JP: no verified legacy result ({error})"),
    }
}
