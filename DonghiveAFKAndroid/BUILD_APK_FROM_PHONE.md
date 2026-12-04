# Build APK lewat GitHub (tanpa Android Studio)

Workflow `.github/workflows/build-apk.yml` akan mengompilasi APK di GitHub Actions.

## Langkah
1. Buat repository GitHub baru, misalnya `DonghiveAFKGuardian`.
2. Upload seluruh isi folder `DonghiveAFKAndroid` ke repository tersebut. Pastikan folder `.github/workflows` ikut terunggah.
3. Buka tab **Actions** pada repository.
4. Pilih workflow **Build Donghive AFK Guardian APK**.
5. Tekan **Run workflow** jika workflow belum berjalan otomatis.
6. Tunggu sampai proses selesai. Jika gagal, buka log job `build` untuk melihat error.
7. Pada hasil run yang berhasil, cari bagian **Artifacts**, lalu unduh `DonghiveAFKGuardian-debug-apk`.
8. Ekstrak ZIP artifact dan instal `app-debug.apk` di HP Android.

## Catatan
- APK ini adalah build debug/alpha, belum APK rilis bertanda tangan untuk distribusi publik.
- Build berhasil tidak berarti deteksi layar sudah cocok dengan tampilan Donghive di HP. Uji dahulu dengan Auto Next nonaktif.
- Android akan meminta izin Screen Capture dan Accessibility. Berikan izin hanya jika kamu memahami fungsinya.
- Jangan mengaktifkan Auto Next sebelum indikator kontrol dan progress terdeteksi benar.
