use std::{env, fs, path::PathBuf, process::Command};

fn main() {
    println!("cargo:rerun-if-changed=windows/build.rs");
    if env::var_os("CARGO_FEATURE_WINDOWS_SHELL").is_none()
        || env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows")
    {
        return;
    }
    let out = PathBuf::from(env::var_os("OUT_DIR").unwrap());
    for path in [
        "windows/atlas.py",
        "../assets/cue/svg",
        "../assets/launcher/windows/Shelfskip.ico",
    ] {
        println!("cargo:rerun-if-changed={path}");
    }
    fs::copy(
        "../assets/launcher/windows/Shelfskip.ico",
        out.join("Shelfskip.ico"),
    )
    .unwrap();
    assert!(
        Command::new("python3")
            .arg("windows/atlas.py")
            .arg(&out)
            .status()
            .unwrap()
            .success()
    );

    let version = env!("CARGO_PKG_VERSION");
    let numbers = version.replace('.', ",");
    let rc = out.join("shelfskip.rc");
    let obj = out.join("shelfskip.o");
    fs::write(
        &rc,
        format!(
            r#"
1 ICON "Shelfskip.ico"
1 VERSIONINFO
 FILEVERSION {numbers},0
 PRODUCTVERSION {numbers},0
 FILEOS 0x40004
 FILETYPE 1
BEGIN
 BLOCK "StringFileInfo"
 BEGIN
  BLOCK "040904b0"
  BEGIN
   VALUE "FileDescription", "Shelfskip"
   VALUE "FileVersion", "{version}"
   VALUE "OriginalFilename", "Shelfskip.exe"
   VALUE "ProductName", "Shelfskip"
   VALUE "ProductVersion", "{version}"
  END
 END
 BLOCK "VarFileInfo"
 BEGIN
  VALUE "Translation", 0x409, 1200
 END
END
"#
        ),
    )
    .unwrap();
    assert!(
        Command::new("x86_64-w64-mingw32-windres")
            .current_dir(&out)
            .arg(&rc)
            .arg(&obj)
            .status()
            .unwrap()
            .success()
    );
    println!(
        "cargo:rustc-link-arg-bin=shelfskip-windows={}",
        obj.display()
    );
}
