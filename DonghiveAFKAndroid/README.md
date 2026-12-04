# Donghive AFK Guardian — Android Standalone (Alpha 1.0)

Aplikasi Android native yang menggantikan dashboard Tkinter + Windows API dari Guardian v0.5. Tidak memakai MuMu, Python, atau komputer saat dijalankan di HP.

## Fitur yang sudah disiapkan

- Dashboard Android sederhana: START, STOP, Auto Next, Uji Next sekali, Activity Log.
- Screen capture Android melalui MediaProjection dan foreground service.
- Analisis frame berdasarkan prinsip `logic.py` v0.5: rasio gelap/terang, perubahan gambar, kondisi layar, pola lima ikon kontrol, dan thumb bar progres biru.
- Interaksi layar melalui Android Accessibility Service.
- Auto Next nonaktif setiap kali service dimulai; harus diaktifkan manual.
- STOP menghentikan monitoring dan menonaktifkan Auto Next.
- Batas pengaman: minimal 30 detik kondisi gelap + teks, progress minimal 97%, maksimal 3 Next per 10 menit, cooldown 90 detik.
- Jika Next sudah ditekan tetapi episode baru tidak terkonfirmasi dalam 40 detik, Auto Next dimatikan. Tidak ada klik ulang otomatis setelah Next sungguhan agar tidak melompati episode.
- Foreground notification agar service terlihat saat berjalan.

## Persyaratan

- Android 8.0 (API 26) atau lebih baru.
- Android Studio versi terbaru yang mendukung Android Gradle Plugin 8.7.3.
- Android SDK Platform 35 dan JDK 17.
- Perangkat harus mengizinkan MediaProjection dan Accessibility Service.

## Build APK

1. Ekstrak folder project.
2. Buka Android Studio → **Open** → pilih folder `DonghiveAFKAndroid`.
3. Tunggu Gradle Sync dan instal Android SDK Platform 35 jika diminta.
4. Pilih **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
5. APK debug biasanya berada di `app/build/outputs/apk/debug/app-debug.apk`.

## Cara uji di HP

1. Instal APK.
2. Buka aplikasi Guardian.
3. Tekan **AKTIFKAN AKSESIBILITAS**, lalu aktifkan layanan Donghive AFK Guardian di pengaturan Android.
4. Kembali ke Guardian dan tekan **MULAI MONITORING**.
5. Setujui dialog berbagi/rekam layar Android.
6. Buka Donghive. Pastikan pemutar video terlihat dan layar tidak terkunci.
7. Periksa Activity Log ketika video berjalan dan ketika episode berakhir.
8. Uji dulu dengan Auto Next nonaktif. Setelah deteksi kontrol dan progress terbukti cocok, aktifkan Auto Next.
9. STOP selalu tersedia di dashboard dan notifikasi.

## Batasan penting — perlu uji pada aplikasi Donghive yang sebenarnya

Ini adalah port Android awal, bukan jaminan bahwa koordinat dan warna UI Donghive cocok pada semua HP. Versi Windows v0.5 diuji pada jendela MuMu 1930×1034; Android HP mempunyai rasio layar, orientasi, warna kontrol, dan posisi progress bar yang dapat berbeda. Deteksi Next saat ini masih memakai pola lima ikon simetris dan thumb progres biru di bagian bawah seperti logika sumber. Jika UI Android Donghive berbeda, Guardian sengaja menolak menekan Next daripada menebak.

MediaProjection juga membutuhkan persetujuan pengguna setiap sesi dan beberapa aplikasi dapat memblokir tangkapan layar (misalnya konten yang memakai proteksi layar). Android/OEM dapat menghentikan service karena penghemat baterai. Izinkan aktivitas latar belakang untuk Guardian dan jangan paksa berhenti aplikasinya.

Layar harus tetap menyala selama monitoring. Wake lock menjaga CPU tetap aktif, tetapi tidak semua perangkat mengizinkan aplikasi mempertahankan layar menyala saat aplikasi lain berada di depan. Atur batas waktu layar ke nilai panjang dan pantau suhu/baterai perangkat.

## Catatan keamanan

- Guardian hanya meminta izin aksesibilitas untuk mengirim ketukan yang sudah diverifikasi; tidak membaca isi jendela aplikasi lain melalui Accessibility.
- Screenshot diproses lokal di perangkat dan tidak dikirim ke server.
- Jangan aktifkan Auto Next sebelum melihat hasil log dan menguji satu episode secara langsung.
