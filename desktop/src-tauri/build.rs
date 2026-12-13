fn main() {
    // Ikon ditanam ke .exe oleh tauri-build; pastikan ikut dibangun ulang kalau logonya berubah.
    println!("cargo:rerun-if-changed=icons/icon.ico");
    println!("cargo:rerun-if-changed=icons");
    tauri_build::build()
}
