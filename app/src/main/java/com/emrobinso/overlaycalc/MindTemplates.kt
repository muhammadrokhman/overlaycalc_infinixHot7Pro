package com.emrobinso.overlaycalc

/** Template prompt sub tab Tempel (murni, tanpa API Android). [video] = prompt Wan 2.2, bukan mindmap. */
class MindTemplate(val id: String, val category: String, val title: String, val text: String, val video: Boolean = false)

object MindTemplates {
    const val MAX_FAVORITES = 5
    const val FAVORITES = "Favorit"
    private const val VIDEO = "Video Wan 2.2"

    private const val RULES =
        "Jawab hanya XML FreeMind (.mm) valid, tanpa penjelasan.\n" +
            "Awali <map version=\"1.0.1\">, satu node akar, gunakan <node TEXT=\"...\">.\n" +
            "Cabang utama diberi POSITION=\"right\" atau \"left\" secara seimbang. Maksimal 3 tingkat."

    private fun mind(id: String, category: String, title: String, task: String) =
        MindTemplate(id, category, title, "$task\n$RULES")

    private fun video(id: String, title: String, prompt: String) = MindTemplate(id, VIDEO, title, prompt, true)

    val all: List<MindTemplate> = listOf(
        mind("std", "Populer", "Standar", "Buat mindmap tentang [TOPIK]."),
        mind("ide", "Populer", "Ide Kreatif", "Brainstorming tentang [TOPIK]: 5 cabang utama dengan sudut pandang berbeda, masing-masing 3 ide yang tidak biasa."),
        mind("aksi", "Populer", "Rencana Aksi", "Susun rencana aksi untuk [TOPIK] dengan cabang utama: Tujuan, Langkah, Sumber Daya, Risiko, Jadwal."),
        mind("swot", "Populer", "Analisis SWOT", "Buat analisis SWOT [TOPIK] dengan cabang: Kekuatan, Kelemahan, Peluang, Ancaman, lalu Strategi."),
        mind("5w1h", "Populer", "5W1H", "Bedah [TOPIK] dengan 5W1H: Apa, Siapa, Kapan, Di Mana, Mengapa, Bagaimana."),
        mind("prokon", "Populer", "Pro & Kontra", "Timbang [TOPIK] dengan cabang: Kelebihan, Kekurangan, Alternatif, Kesimpulan."),
        mind("akar", "Populer", "Akar Masalah", "Cari akar masalah [TOPIK] dengan cabang: Orang, Proses, Alat, Bahan, Lingkungan; tiap cabang berisi sebab dan solusi."),
        video("v_potret", "Potret Hidup",
            "The subject slowly turns their eyes toward the camera, then gives a gentle, natural smile and blinks softly. Their chest rises with calm breathing while a few strands of hair drift in a light breeze. The head tilts slightly near the end, holding eye contact. The camera stays steady at eye level with the original framing, and the lighting remains soft and consistent throughout the shot."),
        video("v_pushin", "Push-in Sinematik",
            "The subject holds a calm pose and slowly lifts their gaze toward the lens, lips relaxing into a faint smile. Fabric and hair move gently with a soft breeze, and the background light shimmers subtly. The camera performs one slow, smooth push-in from the current framing toward the face, ending in a close view while the eyes stay sharp and focused on the viewer."),
        video("v_tawa", "Tertawa Natural",
            "The subject looks at the camera, pauses for a moment, then breaks into a warm, genuine laugh. Their shoulders lift gently, their eyes narrow with joy, and their head dips slightly before rising again with a relaxed smile. Hair sways softly with the movement. The camera stays still at the original framing, keeping the face clearly visible from start to finish."),
        video("v_rambut", "Angin & Rambut",
            "A gentle wind arrives from one side and slowly lifts the subject's hair and loose fabric. The subject closes their eyes briefly, raises their chin a little, and breathes in, then opens their eyes toward the horizon with a peaceful expression. Small background elements sway in the same direction. The camera remains steady, holding the original composition for a calm, continuous motion."),
        video("v_pov", "POV Uluran Tangan",
            "First-person POV shot. The viewer's right hand enters slowly from the lower right corner, palm up, and stops in front of the subject. The subject looks down at the hand, then up into the lens, smiles warmly, and gently places their own hand on it. Their hair moves slightly as they lean in a little. The view has subtle handheld head movement and stays focused on the subject."),
        video("v_produk", "Produk Orbit",
            "The product stays perfectly still and centered while soft highlights glide slowly across its surface, revealing texture and edges. Light reflections shift smoothly, and a gentle shadow follows underneath. The camera makes one slow, smooth orbit of about thirty degrees to the right, keeping the product sharp and fully in frame, then eases to a stop on a clean front-side angle."),
        video("v_alam", "Pemandangan Bergerak",
            "Clouds drift slowly across the sky while leaves and grass sway gently in a light wind. Any water in the scene ripples softly and reflects shifting light. Sunlight grows slightly warmer as the moment passes. The camera glides forward slowly and smoothly from the current viewpoint, revealing gentle depth between the foreground and the distance, with calm, continuous movement until the end."),
        video("v_hewan", "Hewan Lucu",
            "The animal looks around curiously, then turns its head toward the camera and tilts it to one side. Its ears twitch, its eyes blink slowly, and its fur ripples lightly with each breath. After a short pause it leans a little closer to sniff toward the lens. The camera stays low and steady, keeping the animal centered and clearly visible throughout."),
        mind("sm_kalender", "Sosmed", "Kalender Konten 30 Hari", "Sebagai social media specialist, susun kalender konten 30 hari untuk [TOPIK]: cabang Minggu 1 sampai 4, tiap ide memuat format dan tujuan."),
        mind("sm_hook", "Sosmed", "Hook Video Pendek", "Buat hook 3 detik pertama untuk video tentang [TOPIK] dengan cabang: Pertanyaan, Fakta Mengejutkan, Masalah, Cerita, Tantangan."),
        mind("sm_script", "Sosmed", "Script Reels/TikTok", "Rancang script video 30 detik tentang [TOPIK]: Hook, Masalah, Solusi, Bukti, Ajakan; tiap cabang berisi adegan, teks layar, dan narasi."),
        mind("sm_persona", "Sosmed", "Persona Audiens", "Buat persona audiens untuk [TOPIK] dengan cabang: Demografi, Masalah, Keinginan, Kebiasaan Online, Pesan yang Cocok."),
        mind("sm_pilar", "Sosmed", "Pilar Konten & Hashtag", "Tentukan 4 pilar konten untuk [TOPIK], tiap pilar berisi contoh judul, gaya caption, dan hashtag."),
        mind("sm_kompetitor", "Sosmed", "Analisis Kompetitor", "Susun kerangka analisis kompetitor [TOPIK]: Akun Acuan, Jenis Konten, Frekuensi, Interaksi, Celah Peluang. Tandai data yang perlu dicek."),
        mind("sm_kampanye", "Sosmed", "Rencana Kampanye", "Rencanakan kampanye media sosial [TOPIK]: Tujuan, Audiens, Pesan Utama, Kanal, Jadwal, Anggaran, Metrik."),
        mind("bl_ringkas", "Belajar", "Ringkasan Materi", "Ringkas materi [TOPIK] untuk dipelajari: Konsep Inti, Istilah, Contoh, Kesalahan Umum, Pertanyaan Latihan."),
        mind("bl_tutorial", "Belajar", "Tutorial Langkah", "Buat tutorial [TOPIK] untuk pemula: Persiapan, Langkah berurutan, Tips, Masalah Umum, Cara Cek Hasil."),
        mind("bl_feynman", "Belajar", "Teknik Feynman", "Jelaskan [TOPIK] dengan teknik Feynman: Penjelasan Sederhana, Analogi, Bagian yang Sering Membingungkan, Penjelasan Ulang."),
        mind("bl_jadwal", "Belajar", "Jadwal Belajar", "Susun rencana belajar [TOPIK] 4 minggu: target, materi, latihan, dan evaluasi tiap minggu."),
        mind("bl_ujian", "Belajar", "Persiapan Ujian", "Siapkan ujian [TOPIK]: Materi Prioritas, Rumus atau Poin Hafalan, Tipe Soal, Contoh Soal, Strategi Waktu."),
        mind("bl_banding", "Belajar", "Bandingkan Konsep", "Bandingkan konsep dalam [TOPIK]: Persamaan, Perbedaan, Contoh, Kapan Dipakai."),
        mind("um_rapat", "Umum", "Notulen Rapat", "Susun notulen rapat tentang [TOPIK]: Agenda, Pembahasan, Keputusan, Tugas, Tenggat."),
        mind("um_proyek", "Umum", "Rencana Proyek", "Rencanakan proyek [TOPIK]: Ruang Lingkup, Tahapan, Peran, Jadwal, Risiko, Ukuran Berhasil."),
        mind("um_putus", "Umum", "Ambil Keputusan", "Bantu memutuskan [TOPIK]: Pilihan, Kriteria, Nilai tiap pilihan, Risiko, Rekomendasi."),
        mind("um_jalan", "Umum", "Rencana Perjalanan", "Rencanakan perjalanan ke [TOPIK]: Transportasi, Penginapan, Agenda Harian, Anggaran, Barang Bawaan."),
        mind("um_uang", "Umum", "Anggaran", "Buat anggaran untuk [TOPIK]: Pemasukan, Kebutuhan, Keinginan, Tabungan, Dana Darurat."),
        mind("um_smart", "Umum", "Target SMART", "Ubah [TOPIK] menjadi target SMART: Spesifik, Terukur, Dapat Dicapai, Relevan, Batas Waktu, Kebiasaan Harian.")
    )

    val categories: List<String> = all.map { it.category }.distinct()

    fun byId(id: String): MindTemplate? = all.firstOrNull { it.id == id }

    /** Pasang/lepas favorit; daftar tidak berubah bila sudah penuh. */
    fun toggleFavorite(current: List<String>, id: String): List<String> = when {
        id in current -> current - id
        current.size >= MAX_FAVORITES -> current
        else -> current + id
    }
}
